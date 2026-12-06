# bouncer-server

The community report database for [Bouncer](../README.md). Anyone can add a
report, anyone can view them, **nothing can ever be deleted** — and the
Bouncer app consumes a signed nightly snapshot to label suspected spam.

## Why this exists

The app is local-first by design: no account, no telemetry, no cloud. When a
number is not on a user's block list, the app still wants to know whether the
*community* has been getting spammed by it. This server is that community: a
public, append-only report log plus a signed derived snapshot.

## Security model

| Concern | Mechanism |
|---|---|
| Append-only (structural) | The API connects as role `bouncer_writer` (INSERT, SELECT only); the aggregate as `bouncer_reader` (SELECT only). No UPDATE/DELETE grant exists, so even a compromised server cannot modify or erase history. |
| No accounts | Reporters present a self-minted random token (the app's device UUID; the web a server-minted `brt` cookie). No names, emails, or accounts. |
| No device identifiers | The DB stores `sha256(salt ∥ token)` — never the raw token, so the database cannot be inverted back into identities. IMEI/MAC/ANDROID_ID are never accepted. |
| No raw IPs | Stored as `sha256(salt ∥ ip)` — a flood signal, not an identifier. |
| Number gate | `CHECK (number ~ '^[0-9]{5,15}$')` at the DB level; 3-digit short codes can't even enter the raw log. |
| Rate limits | Per-IP 10/min, 100/day (in memory). Per-token: one report per number per 24 h (dedup), 25 distinct numbers/day (DB). |
| Sybil / flood policy | Nightly aggregate excludes tokens with >100 reports/30 d and IP hashes with >1000 reports/30 d from the *derived* snapshot. The raw log is untouched — caps are policy over immutable data. |
| Emergency floor | Emergency numbers (mirrored from `NumberNormalizer.EMERGENCY`) are excluded from the snapshot: they can never be labelled spam. |

**Raw vs derived.** The `reports` table is an immutable audit log. The
snapshot is a derived, signed artifact. Policy (thresholds, exclusions) can
change at any time without touching history — the raw log always preserves
everything that was reported.

## Snapshot format

`{"version","generated","total_reports","numbers":[],"counts":[],"first_seen":[],"last_seen":[]}`
— parallel arrays, sorted by count desc. `version = YYYY-MM-DD-` + first 8 hex
of a content hash. The signature is **not** in the JSON: it is delivered as
the `X-Sig` header (base64 ASN.1 DER ECDSA P-256 over the exact served bytes)
and as `.sig` sidecar files. The app verifies the signature before trusting
anything.

## Setup

Prerequisites: Go ≥ 1.27 (the snapshot signing uses the modern crypto/ecdsa
API), a Postgres 14+ database, Docker (optional, for the database).

```sh
# 1. Database (scratch/example)
docker run -d --name bouncer-pg \
  -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=postgres \
  -p 5432:5432 postgres:16-alpine

# 2. Signing key (keep the seed secret; the public key ships in the app)
./bouncer-server genkey

# 3. Create the database, tables and least-privilege roles
./bouncer-server initdb \
  -db postgres://postgres:postgres@127.0.0.1:5432/postgres \
  -db-name bouncer \
  -writer-pass '…strong…' -reader-pass '…strong…'

# 4. Serve the API
./bouncer-server serve \
  -db postgres://bouncer_writer:…@127.0.0.1:5432/bouncer \
  -addr 127.0.0.1:8480 -salt '…secret…' -ip-salt '…secret…' -snapdir snapshots

# 5. Nightly (cron): build the signed snapshot
./bouncer-server aggregate \
  -db postgres://bouncer_reader:…@127.0.0.1:5432/bouncer \
  -key <seed-hex> -snapdir snapshots

# 6. Verify any snapshot (URL or local file)
./bouncer-server verify -src http://127.0.0.1:8480/snapshot/latest -key <public-hex>
```

Every flag has an environment fallback: `BOUNCER_DB`, `BOUNCER_ADDR`,
`BOUNCER_SALT`, `BOUNCER_IP_SALT`, `BOUNCER_SNAPDIR`, `BOUNCER_SIGN_KEY`,
`BOUNCER_ADMIN_DSN`, `BOUNCER_DBNAME`, `BOUNCER_WRITER_PASS`,
`BOUNCER_READER_PASS`, `BOUNCER_SNAP_URL`.

## Endpoints

| Method & path | Purpose |
|---|---|
| `POST /report` | `{"number","token","client"}` — the app's report action. 202 accepted, 200+`dedup` already counted, 429 capped, 400 malformed. |
| `GET /report?number=` | Public view: count, first/last seen, last 20 timestamps. |
| `GET /` / `GET /number/{n}` | Anonymous web reporting + browse (cookie token, same pipeline). |
| `GET /snapshot/{file}` | `latest` (with `X-Sig`/`X-Version`) or any historical `<version>.json`/`.sig`. |
| `GET /healthz` | `{ok, reports, numbers}`. |

## Threat model, honestly

- Sybil attacks are **best-effort**: a determined attacker can mint many
  tokens from many IPs. Caps and the sybil filter bound the damage; the raw
  log stays truthful. The label is "suspected spam" — it never auto-blocks a
  real contact, which is the app's hard rule.
- The signing seed is a single point of trust for snapshot authenticity.
  Keep it off-box; rotate by shipping the new public key in an app release.
- In-memory rate limits reset on restart — the per-token DB caps are the
  durable line.
