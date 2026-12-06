package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"html/template"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

const pageStyle = `
body{background:#14120f;color:#e8e2d5;font:14px/1.5 ui-monospace,Menlo,Consolas,monospace;max-width:720px;margin:2rem auto;padding:0 1rem}
h1{font-size:1.4rem;margin-bottom:.3rem}
.sub{color:#9a917e}
table{width:100%;border-collapse:collapse;margin:1rem 0}
td,th{border-bottom:1px solid #2c2822;padding:.35rem .5rem;text-align:left}
th{color:#9a917e;font-weight:normal}
input{background:#1e1b16;border:1px solid #3a342b;color:inherit;padding:.5rem;font:inherit;width:13rem}
button{background:#e8e2d5;color:#14120f;border:0;padding:.5rem 1rem;font:inherit;cursor:pointer}
.msg{color:#c9a227}
a{color:#e8e2d5}
`

var homeTmpl = template.Must(template.New("home").Parse(`<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Bouncer — community reports</title><style>` + pageStyle + `</style></head>
<body>
<h1>Bouncer · community reports</h1>
<p class="sub">{{.Total}} reports on {{.Numbers}} numbers. Reports are append-only: they can never be deleted.</p>
{{if .Msg}}<p class="msg">{{.Msg}}</p>{{end}}
<table><tr><th>number</th><th>reports</th><th>last seen</th></tr>
{{range .Top}}<tr><td><a href="/number/{{.Number}}">{{.Number}}</a></td><td>{{.Count}}</td><td>{{.LastStr}}</td></tr>
{{else}}<tr><td colspan="3" class="sub">no reports yet — be the first</td></tr>{{end}}
</table>
<form method="post" action="/report-form">
<input name="number" placeholder="e.g. 27812345678" required pattern="[0-9+\s]{5,16}" autofocus>
<button>Report a number</button>
</form>
<p class="sub">Reporting stores the number plus a random token this browser minted — no account, no name, no device identifiers. One report per number per day per token.</p>
</body></html>`))

var numberTmpl = template.Must(template.New("number").Parse(`<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Bouncer — {{.Number}}</title><style>` + pageStyle + `</style></head>
<body>
<h1>Number {{.Number}}</h1>
{{if .Msg}}<p class="msg">{{.Msg}}</p>{{end}}
{{if .Count}}
<p>{{.Count}} reports · first seen {{.FirstStr}} · last seen {{.LastStr}}</p>
<table><tr><th>reported at</th></tr>
{{range .Recent}}<tr><td>{{.}}</td></tr>{{end}}
</table>
{{else}}<p class="sub">No reports for this number.</p>{{end}}
<p><a href="/">&larr; all reports</a></p>
</body></html>`))

var (
	snapFileRe   = regexp.MustCompile(`^[0-9a-z.\-]+$`)
	fmtTimeShort = "2 Jan 15:04"
)

// ensureCookie mints the browser's anonymous token (the web equivalent of
// the app's self-minted UUID): 16 random bytes, one year, HttpOnly.
func (s *server) ensureCookie(w http.ResponseWriter, r *http.Request) {
	if c, err := r.Cookie("brt"); err == nil && tokenRe.MatchString(c.Value) {
		return
	}
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return
	}
	http.SetCookie(w, &http.Cookie{
		Name:     "brt",
		Value:    hex.EncodeToString(b),
		Path:     "/",
		MaxAge:   365 * 24 * 3600,
		HttpOnly: true,
		SameSite: http.SameSiteLaxMode,
	})
}

type topRowView struct {
	Number  string
	Count   int
	LastStr string
}

type homeData struct {
	Total   int
	Numbers int
	Top     []topRowView
	Msg     string
}

func (s *server) handleHome(w http.ResponseWriter, r *http.Request) {
	s.ensureCookie(w, r)
	total, numbers, err := s.store.totals()
	if err != nil {
		http.Error(w, "db error", http.StatusInternalServerError)
		return
	}
	top, _ := s.store.top(20)
	data := homeData{Total: total, Numbers: numbers, Msg: r.URL.Query().Get("msg")}
	for _, t := range top {
		data.Top = append(data.Top, topRowView{t.Number, t.Count, t.Last.UTC().Format(fmtTimeShort)})
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	if err := homeTmpl.Execute(w, data); err != nil {
		log.Printf("home template: %v", err)
	}
}

type numberData struct {
	Number   string
	Count    int
	FirstStr string
	LastStr  string
	Recent   []string
	Msg      string
}

func (s *server) handleNumberPage(w http.ResponseWriter, r *http.Request) {
	s.ensureCookie(w, r)
	number := normalizeNumber(r.PathValue("n"))
	if !numberRe.MatchString(number) {
		http.Error(w, "number must be 5-15 digits", http.StatusBadRequest)
		return
	}
	v, err := s.store.reportView(number)
	if err != nil {
		http.Error(w, "db error", http.StatusInternalServerError)
		return
	}
	data := numberData{Number: number, Count: v.Count, Msg: r.URL.Query().Get("msg")}
	if v.Count > 0 {
		data.FirstStr = v.First.UTC().Format(fmtTimeShort)
		data.LastStr = v.Last.UTC().Format(fmtTimeShort)
		for _, t := range v.Recent {
			data.Recent = append(data.Recent, t.UTC().Format(fmtTimeShort))
		}
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	if err := numberTmpl.Execute(w, data); err != nil {
		log.Printf("number template: %v", err)
	}
}

// handleWebReport is the anonymous web reporter: the cookie token flows
// through the exact same pipeline as the app's device token.
func (s *server) handleWebReport(w http.ResponseWriter, r *http.Request) {
	s.ensureCookie(w, r)
	number := normalizeNumber(r.FormValue("number"))
	token := ""
	if c, err := r.Cookie("brt"); err == nil {
		token = c.Value
	}
	err := s.record(clientIP(r, s.trustProxy), token, number, "bouncer-web/1")
	switch {
	case err == nil:
		http.Redirect(w, r, "/number/"+url.PathEscape(number), http.StatusSeeOther)
	case errors.Is(err, errDup):
		http.Redirect(w, r, "/number/"+url.PathEscape(number)+"?msg=already%20counted%20by%20you%20today", http.StatusSeeOther)
	default:
		http.Redirect(w, r, "/?msg="+url.QueryEscape(err.Error()), http.StatusSeeOther)
	}
}

// handleSnapshot serves the signed snapshot files.
//
//	GET /snapshot/latest       — latest body; X-Sig carries the ECDSA
//	                             P-256 signature (base64 ASN.1 DER) over
//	                             the exact bytes,
//	                             X-Version/ETag carry the version.
//	                             If-None-Match matching the ETag → 304.
//	GET /snapshot/<v>.json    — a specific historical version (immutable)
//	GET /snapshot/<v>.sig     — its signature
//
// The app verifies the signature before trusting any of it.
func (s *server) handleSnapshot(w http.ResponseWriter, r *http.Request) {
	file := r.PathValue("file")
	if file == "" || !snapFileRe.MatchString(file) || strings.Contains(file, "..") {
		http.Error(w, "not found", http.StatusNotFound)
		return
	}
	if file == "latest" || file == "latest.json" {
		body, err := os.ReadFile(filepath.Join(s.snapDir, "latest.json"))
		if err != nil {
			http.Error(w, "no snapshot yet — run the aggregate job", http.StatusServiceUnavailable)
			return
		}
		sig, err := os.ReadFile(filepath.Join(s.snapDir, "latest.sig"))
		if err != nil {
			http.Error(w, "snapshot missing signature", http.StatusInternalServerError)
			return
		}
		var snap Snapshot
		_ = json.Unmarshal(body, &snap)
		// Cheap change check: clients send the version they hold (ETag form,
		// possibly a comma list); 304 means nothing to download.
		if inm := r.Header.Get("If-None-Match"); inm != "" {
			etag := `"` + snap.Version + `"`
			if strings.Contains(inm, etag) || inm == snap.Version {
				w.Header().Set("ETag", etag)
				w.Header().Set("Cache-Control", "public, max-age=3600")
				w.WriteHeader(http.StatusNotModified)
				return
			}
		}
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("X-Sig", strings.TrimSpace(string(sig)))
		w.Header().Set("X-Version", snap.Version)
		w.Header().Set("ETag", `"`+snap.Version+`"`)
		w.Header().Set("Cache-Control", "public, max-age=3600")
		_, _ = w.Write(body)
		return
	}
	switch {
	case strings.HasSuffix(file, ".json"), strings.HasSuffix(file, ".sig"), file == "key.pub":
		http.ServeFile(w, r, filepath.Join(s.snapDir, file))
	default:
		http.Error(w, "not found", http.StatusNotFound)
	}
}
