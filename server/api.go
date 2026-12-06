package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"regexp"
	"strings"
)

var (
	numberRe = regexp.MustCompile(`^[0-9]{5,15}$`)
	tokenRe  = regexp.MustCompile(`^[A-Za-z0-9_-]{8,128}$`)
)

const (
	maxPerIPMinute = 10
	maxPerIPDay    = 100
	maxTokenPerDay = 25
	maxBodyBytes   = 1 << 10
)

var (
	errBadNumber  = errors.New("number must be 5-15 digits")
	errBadToken   = errors.New("missing or invalid token")
	errRateLimit  = errors.New("rate limit exceeded, try again later")
	errDup        = errors.New("already reported in the last 24 h")
	errTokenLimit = errors.New("daily report limit reached for this device")
)

type server struct {
	store      *store
	limiter    *limiter
	tokenSalt  string
	ipSalt     string
	snapDir    string
	trustProxy bool
}

func cmdServe(args []string) error {
	fs := newFlagSet("serve")
	db := fs.String("db", envOr("BOUNCER_DB", "postgres://bouncer_writer@127.0.0.1:5432/bouncer"),
		"DSN — use the bouncer_writer role")
	schema := fs.String("schema", envOr("BOUNCER_SCHEMA", ""),
		"schema holding the tables (multi-schema hosts such as Supabase); empty = the DSN's default search_path")
	addr := fs.String("addr", envOr("BOUNCER_ADDR", "127.0.0.1:8480"), "listen address")
	tokenSalt := fs.String("salt", envOr("BOUNCER_SALT", ""), "secret salt for hashing report tokens")
	ipSalt := fs.String("ip-salt", envOr("BOUNCER_IP_SALT", ""), "secret salt for hashing client IPs")
	snapDir := fs.String("snapdir", envOr("BOUNCER_SNAPDIR", "snapshots"), "directory of snapshot files")
	trust := fs.Bool("trust-proxy", false, "take the client IP from the first X-Forwarded-For entry")
	fs.Parse(args)
	if *tokenSalt == "" || *ipSalt == "" {
		return errors.New("-salt and -ip-salt (or BOUNCER_SALT / BOUNCER_IP_SALT) are required")
	}
	dsn, err := withSchema(*db, *schema)
	if err != nil {
		return err
	}
	st, err := newStore(dsn)
	if err != nil {
		return err
	}
	s := &server{
		store:      st,
		limiter:    newLimiter(maxPerIPMinute, maxPerIPDay),
		tokenSalt:  *tokenSalt,
		ipSalt:     *ipSalt,
		snapDir:    *snapDir,
		trustProxy: *trust,
	}
	mux := http.NewServeMux()
	mux.HandleFunc("POST /report", s.handleReport)
	mux.HandleFunc("GET /report", s.handleReportView)
	mux.HandleFunc("GET /healthz", s.handleHealth)
	mux.HandleFunc("GET /", s.handleHome)
	mux.HandleFunc("GET /number/{n}", s.handleNumberPage)
	mux.HandleFunc("POST /report-form", s.handleWebReport)
	mux.HandleFunc("GET /snapshot/{file}", s.handleSnapshot)
	log.Printf("bouncer-server listening on %s (snapdir %s)", *addr, *snapDir)
	return http.ListenAndServe(*addr, mux)
}

// normalizeNumber strips whitespace and a leading '+'; the rest is the
// server's one transformation. The app already sends full international
// digits; this is for humans typing "027…" or "+27…".
func normalizeNumber(s string) string {
	return strings.TrimPrefix(strings.TrimSpace(s), "+")
}

// record is the shared report pipeline for the JSON API and the web form:
// validate → rate limit → dedup → per-token daily cap → insert.
func (s *server) record(ip, token, number, client string) error {
	if !numberRe.MatchString(number) {
		return errBadNumber
	}
	if !tokenRe.MatchString(token) {
		return errBadToken
	}
	if s.limiter.hit(ip) {
		return errRateLimit
	}
	th := hashID(s.tokenSalt, token)
	iph := hashID(s.ipSalt, ip)
	dup, err := s.store.dedupExists(th, number)
	if err != nil {
		return err
	}
	if dup {
		return errDup
	}
	n, err := s.store.tokenDistinct24h(th)
	if err != nil {
		return err
	}
	if n >= maxTokenPerDay {
		return errTokenLimit
	}
	return s.store.insertReport(number, th, iph, client)
}

// hashID is the one-way step: the database stores sha256(salt || id),
// never the token or IP itself, and the salt never leaves the server.
func hashID(salt, id string) string {
	h := sha256.Sum256([]byte(salt + ":" + id))
	return hex.EncodeToString(h[:])
}

func clientIP(r *http.Request, trustProxy bool) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	if trustProxy {
		if xff := r.Header.Get("X-Forwarded-For"); xff != "" {
			return strings.TrimSpace(strings.Split(xff, ",")[0])
		}
	}
	return host
}

type reportPayload struct {
	Number string `json:"number"`
	Token  string `json:"token"`
	Client string `json:"client"`
}

// handleReport is the app-facing endpoint.
//
//	202 {"ok":true}                 — new report stored
//	200 {"ok":true,"dedup":true}   — this device already reported it (24 h)
//	429                             — per-IP or per-token cap reached
//	400                             — malformed number or token
func (s *server) handleReport(w http.ResponseWriter, r *http.Request) {
	body, _ := io.ReadAll(io.LimitReader(r.Body, maxBodyBytes+1))
	if len(body) > maxBodyBytes {
		http.Error(w, "body too large", http.StatusRequestEntityTooLarge)
		return
	}
	var p reportPayload
	if err := json.Unmarshal(body, &p); err != nil {
		http.Error(w, "bad JSON", http.StatusBadRequest)
		return
	}
	s.reportJSON(w, clientIP(r, s.trustProxy), strings.TrimSpace(p.Token),
		normalizeNumber(p.Number), p.Client)
}

func (s *server) reportJSON(w http.ResponseWriter, ip, token, number, client string) {
	switch err := s.record(ip, token, number, client); {
	case err == nil:
		writeJSON(w, http.StatusAccepted, map[string]any{"ok": true})
	case errors.Is(err, errDup):
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "dedup": true})
	case errors.Is(err, errRateLimit), errors.Is(err, errTokenLimit):
		http.Error(w, err.Error(), http.StatusTooManyRequests)
	default:
		http.Error(w, err.Error(), http.StatusBadRequest)
	}
}

// handleReportView is the public "view it" endpoint.
func (s *server) handleReportView(w http.ResponseWriter, r *http.Request) {
	number := normalizeNumber(r.URL.Query().Get("number"))
	if !numberRe.MatchString(number) {
		http.Error(w, "number must be 5-15 digits", http.StatusBadRequest)
		return
	}
	v, err := s.store.reportView(number)
	if err != nil {
		http.Error(w, "db error", http.StatusInternalServerError)
		return
	}
	out := map[string]any{"number": number, "count": v.Count}
	if v.Count > 0 {
		out["first_seen"] = v.First.Unix()
		out["last_seen"] = v.Last.Unix()
		recent := make([]int64, len(v.Recent))
		for i, t := range v.Recent {
			recent[i] = t.Unix()
		}
		out["recent"] = recent
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *server) handleHealth(w http.ResponseWriter, _ *http.Request) {
	reports, numbers, err := s.store.totals()
	if err != nil {
		http.Error(w, "db error", http.StatusInternalServerError)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "reports": reports, "numbers": numbers})
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
