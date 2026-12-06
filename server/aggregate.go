package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// emergencyNumbers must mirror NumberNormalizer.EMERGENCY in the app
// (app/src/main/java/com/sam/bouncer/data/NumberNormalizer.kt). Short codes
// (112/911/999) are already excluded by the 5-15 digit gate; the 5-digit
// SA emergency numbers pass the gate and are excluded here, at policy time.
var emergencyNumbers = []string{"112", "911", "999", "10111", "10128", "10177", "10133", "10122"}

// Sybil policy caps for the derived snapshot (30-day window). A token that
// reports more than maxSybilToken distinct numbers, or an IP hash with more
// than maxSybilIP reports, is treated as a flood and dropped from the
// snapshot. The raw log itself is never touched — caps are policy over
// immutable data.
const (
	maxSybilToken = 100
	maxSybilIP    = 1000
)

// Snapshot is the signed, versioned artifact the app consumes.
// Parallel arrays (numbers[i] ↔ counts[i] ↔ first_seen[i] ↔ last_seen[i])
// keep the payload compact and deterministic. There is deliberately NO
// signature field in the JSON: the signature is a sidecar (X-Sig header
// or .sig file) over the exact served bytes, which is what makes it
// verifiable cross-language.
type Snapshot struct {
	Version      string   `json:"version"`
	Generated    string   `json:"generated"`
	TotalReports int      `json:"total_reports"`
	Numbers      []string `json:"numbers"`
	Counts       []int    `json:"counts"`
	FirstSeen    []int64  `json:"first_seen"`
	LastSeen     []int64  `json:"last_seen"`
}

// aggregateSQL builds the derived view: raw reports with emergency numbers
// excluded and 30-day sybil floods dropped.
func aggregateSQL() string {
	in := strings.Join(emergencyNumbers, "','")
	return `
WITH bad_tokens AS (
    SELECT token FROM reports
    WHERE created_at > now() - interval '30 days'
    GROUP BY token HAVING count(*) > ` + fmt.Sprintf("%d", maxSybilToken) + `
),
bad_ips AS (
    SELECT ip_hash FROM reports
    WHERE created_at > now() - interval '30 days' AND ip_hash IS NOT NULL
    GROUP BY ip_hash HAVING count(*) > ` + fmt.Sprintf("%d", maxSybilIP) + `
)
SELECT r.number, count(*), min(r.created_at), max(r.created_at)
FROM reports r
LEFT JOIN bad_tokens bt ON bt.token = r.token
LEFT JOIN bad_ips bi ON bi.ip_hash = r.ip_hash
WHERE r.number NOT IN ('` + in + `')
  AND bt.token IS NULL AND (r.ip_hash IS NULL OR bi.ip_hash IS NULL)
GROUP BY r.number
ORDER BY count(*) DESC, r.number`
}

func cmdAggregate(args []string) error {
	fs := newFlagSet("aggregate")
	db := fs.String("db", envOr("BOUNCER_DB", "postgres://bouncer_reader@127.0.0.1:5432/bouncer"),
		"DSN — use the bouncer_reader role")
	schema := fs.String("schema", envOr("BOUNCER_SCHEMA", ""),
		"schema holding the tables (multi-schema hosts such as Supabase); empty = the DSN's default search_path")
	snapDir := fs.String("snapdir", envOr("BOUNCER_SNAPDIR", "snapshots"), "snapshot directory")
	key := fs.String("key", envOr("BOUNCER_SIGN_KEY", ""), "P-256 signing seed, hex (32 bytes)")
	genkey := fs.Bool("genkey", false, "print a new signing keypair and exit")
	fs.Parse(args)
	if *genkey {
		return cmdGenKey()
	}
	if *key == "" {
		return errors.New("-key (or BOUNCER_SIGN_KEY) required — run 'genkey' first")
	}
	seed, err := hex.DecodeString(*key)
	if err != nil || len(seed) != 32 {
		return errors.New("-key must be a hex P-256 seed (64 hex chars)")
	}
	// ParseRawPrivateKey validates the scalar (0 < d < n) and rebuilds the
	// public key, so the seed alone is the whole signing credential.
	priv, err := ecdsa.ParseRawPrivateKey(elliptic.P256(), seed)
	if err != nil {
		return errors.New("-key: invalid P-256 seed: " + err.Error())
	}
	dsn, err := withSchema(*db, *schema)
	if err != nil {
		return err
	}
	st, err := newStore(dsn)
	if err != nil {
		return err
	}
	return buildSnapshot(st, *snapDir, priv)
}

func cmdGenKey() error {
	priv, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return err
	}
	seed, err := priv.Bytes()
	if err != nil {
		return err
	}
	pub, err := priv.PublicKey.Bytes()
	if err != nil {
		return err
	}
	fmt.Println("seed (private — keep it secret):", hex.EncodeToString(seed))
	fmt.Println("public (embed in the app):       ", hex.EncodeToString(pub))
	return nil
}

// buildSnapshot runs the aggregate as the reader role, signs the result,
// and writes <version>.json/.sig plus refreshed latest.json/latest.sig.
// Every version is kept forever: the snapshot history is append-only too.
func buildSnapshot(st *store, dir string, priv *ecdsa.PrivateKey) error {
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	rows, err := st.db.Query(aggregateSQL())
	if err != nil {
		return err
	}
	defer rows.Close()

	snap := Snapshot{
		Generated: time.Now().UTC().Format(time.RFC3339),
		Numbers:   []string{},
		Counts:    []int{},
		FirstSeen: []int64{},
		LastSeen:  []int64{},
	}
	for rows.Next() {
		var (
			number string
			count  int
			first  time.Time
			last   time.Time
		)
		if err := rows.Scan(&number, &count, &first, &last); err != nil {
			return err
		}
		snap.Numbers = append(snap.Numbers, number)
		snap.Counts = append(snap.Counts, count)
		snap.FirstSeen = append(snap.FirstSeen, first.Unix())
		snap.LastSeen = append(snap.LastSeen, last.Unix())
	}
	if err := rows.Err(); err != nil {
		return err
	}
	total, _, err := st.totals()
	if err != nil {
		return err
	}
	snap.TotalReports = total

	// Version = date + hash of the content (not the body: the body would
	// then contain the version, which would be circular).
	h := sha256.New()
	for i, n := range snap.Numbers {
		fmt.Fprintf(h, "%s:%d:%d:%d;", n, snap.Counts[i], snap.FirstSeen[i], snap.LastSeen[i])
	}
	snap.Version = time.Now().UTC().Format("2006-01-02") + "-" + hex.EncodeToString(h.Sum(nil))[:8]

	body, err := json.Marshal(snap)
	if err != nil {
		return err
	}
	// Signature is ASN.1 DER over SHA-256(body) — the same encoding Android's
	// JCA "SHA256withECDSA" verifier expects, which is what makes it
	// verifiable cross-language.
	sum := sha256.Sum256(body)
	sig, err := ecdsa.SignASN1(rand.Reader, priv, sum[:])
	if err != nil {
		return err
	}
	writeSnapFile := func(name string, data []byte) error {
		return os.WriteFile(filepath.Join(dir, name), data, 0o644)
	}
	if err := writeSnapFile(snap.Version+".json", body); err != nil {
		return err
	}
	sigB64 := []byte(base64.StdEncoding.EncodeToString(sig) + "\n")
	if err := writeSnapFile(snap.Version+".sig", sigB64); err != nil {
		return err
	}
	if err := writeSnapFile("latest.json", body); err != nil {
		return err
	}
	if err := writeSnapFile("latest.sig", sigB64); err != nil {
		return err
	}
	// The public key lives next to the snapshots; the app ships it embedded.
	// SEC1 uncompressed 04 ‖ x ‖ y (65 bytes, hex) — the bytes the app's JCA
	// verifier splits into its ECPublicKeySpec.
	pub, err := priv.PublicKey.Bytes()
	if err != nil {
		return err
	}
	if err := writeSnapFile("key.pub", []byte(hex.EncodeToString(pub)+"\n")); err != nil {
		return err
	}
	included := 0
	for _, c := range snap.Counts {
		included += c
	}
	log.Printf("snapshot %s: %d numbers, %d reports in view (%d raw, %d excluded by policy), %d bytes",
		snap.Version, len(snap.Numbers), included, total, total-included, len(body))
	return nil
}

// cmdVerify checks a snapshot's ECDSA (SHA-256, P-256) signature. -src is a
// URL (the server's /snapshot/latest) or a local file (with a .sig sidecar).
func cmdVerify(args []string) error {
	fs := newFlagSet("verify")
	src := fs.String("src", envOr("BOUNCER_SNAP_URL", ""), "snapshot URL or local file")
	key := fs.String("key", "", "P-256 public key, hex (x ‖ y, 128 chars)")
	fs.Parse(args)
	if *src == "" || *key == "" {
		return errors.New("-src and -key are required")
	}
	pub, err := hex.DecodeString(*key)
	if err != nil || len(pub) != 65 {
		return errors.New("-key must be a hex uncompressed P-256 public key (04 ‖ x ‖ y, 130 hex chars)")
	}
	var body, sigB64 []byte
	var versionHdr string
	if strings.HasPrefix(*src, "http://") || strings.HasPrefix(*src, "https://") {
		resp, err := http.Get(*src)
		if err != nil {
			return err
		}
		defer resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			return fmt.Errorf("GET %s: %s", *src, resp.Status)
		}
		body, err = io.ReadAll(resp.Body)
		if err != nil {
			return err
		}
		sigB64 = []byte(resp.Header.Get("X-Sig"))
		versionHdr = resp.Header.Get("X-Version")
	} else {
		body, err = os.ReadFile(*src)
		if err != nil {
			return err
		}
		// Sidecar naming mirrors the aggregate writer:
		// latest.json -> latest.sig, <version>.json -> <version>.sig
		sidecar := *src + ".sig"
		if strings.HasSuffix(*src, ".json") {
			sidecar = strings.TrimSuffix(*src, ".json") + ".sig"
		}
		sigB64, err = os.ReadFile(sidecar)
		if err != nil {
			return err
		}
	}
	sig, err := base64.StdEncoding.DecodeString(strings.TrimSpace(string(sigB64)))
	if err != nil {
		return fmt.Errorf("bad signature encoding: %w", err)
	}
	var snap Snapshot
	if err := json.Unmarshal(body, &snap); err != nil {
		return fmt.Errorf("body is not a snapshot: %w", err)
	}
	if versionHdr != "" && snap.Version != versionHdr {
		return fmt.Errorf("SIGNATURE INVALID (version mismatch: header %q, body %q)", versionHdr, snap.Version)
	}
	pubKey, err := ecdsa.ParseUncompressedPublicKey(elliptic.P256(), pub)
	if err != nil {
		return errors.New("-key: invalid public key: " + err.Error())
	}
	sum := sha256.Sum256(body)
	if !ecdsa.VerifyASN1(pubKey, sum[:], sig) {
		return errors.New("SIGNATURE INVALID")
	}
	fmt.Printf("OK: %s (%d numbers, %d bytes)\n", snap.Version, len(snap.Numbers), len(body))
	return nil
}
