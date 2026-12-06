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
	"net/http"
	"os"
	"strings"
)

// Snapshot is the signed, versioned artifact the app consumes.
// Parallel arrays (numbers[i] ↔ counts[i] ↔ first_seen[i] ↔ last_seen[i])
// keep the payload compact and deterministic. There is deliberately NO
// signature field in the JSON: the signature is delivered as the X-Sig
// header or a .sig sidecar over the exact bytes, which is what makes it
// verifiable cross-language. The runtime (deno/) builds and signs these;
// this struct exists so verify can parse and check them.
type Snapshot struct {
	Version      string   `json:"version"`
	Generated    string   `json:"generated"`
	TotalReports int      `json:"total_reports"`
	Numbers      []string `json:"numbers"`
	Counts       []int    `json:"counts"`
	FirstSeen    []int64  `json:"first_seen"`
	LastSeen     []int64  `json:"last_seen"`
}

// cmdGenKey prints a new P-256 signing keypair. The seed (the raw scalar,
// 64 hex chars) is the whole signing credential — it goes to the runtime's
// BOUNCER_SIGN_KEY. The public key (SEC1 uncompressed, 04 ‖ x ‖ y, 130 hex
// chars) is pinned at compile time in the app's
// SnapshotSource.EMBEDDED_PUBKEY and shipped in an app release.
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
		b, err := os.ReadFile(*src)
		if err != nil {
			return err
		}
		body = b
		// Sidecar naming: latest.json -> latest.sig, <version>.json ->
		// <version>.sig.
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
	// Signature is ASN.1 DER over SHA-256(body) — the same encoding
	// Android's JCA "SHA256withECDSA" verifier expects.
	sum := sha256.Sum256(body)
	if !ecdsa.VerifyASN1(pubKey, sum[:], sig) {
		return errors.New("SIGNATURE INVALID")
	}
	fmt.Printf("OK: %s (%d numbers, %d bytes)\n", snap.Version, len(snap.Numbers), len(body))
	return nil
}
