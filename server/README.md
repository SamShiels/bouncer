# Bouncer server

The community report database for [Bouncer](../README.md). Anyone can add a
report, anyone can view them, **nothing can ever be deleted** — and the
Bouncer app consumes a signed nightly snapshot to label suspected spam.

Two parts, one runtime each:

| Part | Language | Role |
|---|---|---|
| `deno/` | TypeScript | **The runtime.** One entry point (`main.ts`) that runs as a Supabase Edge Function or self-hosted: the report API, the web form, snapshot serving, and the nightly aggregate that builds + signs each snapshot. |
| `bouncer-server` | Go (static binary) | **Ops tools only.** `initdb` (one-shot DDL: schema, tables, least-privilege roles, passwords), `genkey` (P-256 signing keypair), `verify` (check any snapshot's signature, offline or over HTTP). |

## Why this exists

The app is local-first by design: no account, no telemetry, no cloud. When a
number is not on a user's block list, the app still wants to know whether the
*community* has been getting spammed by it. This server is that community: a
public, append-only report log plus a signed derived snapshot.

## Security model

| Concern | Mechanism |
|---|---|
| Append-only (structural) | The API connects as role `bouncer_writer` (INSERT, SELECT on reports; SELECT on snapshots); the aggregate as `bouncer_reader` (SELECT on reports; INSERT on snapshots). No UPDATE/DELETE grant exists on *any* table, so even a compromised server cannot modify or erase history. |
| No accounts | Reporters present a self-minted random token (the app's device UUID; the web a server-minted `brt` cookie). No names, emails, or accounts. |
| No device identifiers | The DB stores `sha256(salt ∥ token)` — never the raw token, so the database cannot be inverted back into identities. IMEI/MAC/ANDROID_ID are never accepted. |
| No raw IPs | Stored as `sha256(salt ∥ ip)` — a flood signal, not an identifier. |
| Number gate | `CHECK (number ~ '^[0-9]{5,15}$')` at the DB level; 3-digit short codes can't even enter the raw log. |
| Rate limits | Per-IP 10/min, 100/day — **counted from the append-only log itself** (rolling windows over `ip_hash`), so stateless edge-function instances can't game the caps and they survive restarts. Per-token: one report per number per 24 h (dedup), 25 distinct numbers/day (DB). |
| Sybil / flood policy | Nightly aggregate excludes tokens with >100 reports/30 d and IP hashes with >1000 reports/30 d from the *derived* snapshot. The raw log is untouched — caps are policy over immutable data. |
| Emergency floor | Emergency numbers (mirrored from `NumberNormalizer.EMERGENCY`) are excluded from the snapshot: they can never be labelled spam. |

**Raw vs derived.** The `reports` table is an immutable audit log. The
snapshot is a derived, signed artifact stored in the append-only `snapshots`
table — the reader role can INSERT into it, never UPDATE or DELETE, and the
API role can only SELECT. Policy (thresholds, exclusions) can change at any
time without touching history — the raw log always preserves everything that
was reported.

## Snapshot format

`{"version","generated","total_reports","numbers":[],"counts":[],"first_seen":[],"last_seen":[]}`
— parallel arrays, sorted by count desc. `version = YYYY-MM-DD-` + first 8 hex
of a content hash (deterministic: re-running the aggregate is an idempotent
no-op via the `UNIQUE` version column). The signature is **not** in the JSON:
it is stored alongside the payload in `snapshots` and delivered as the
`X-Sig` header (base64 ASN.1 DER ECDSA P-256 over the exact served bytes).
The app verifies the signature before trusting anything.

## Self-hosted setup

Prerequisites: Deno ≥ 2, Go ≥ 1.27 (ops tools only), Postgres 14+, Docker
(optional, for the database). The runtime's database driver is `npm:pg`
(standard Postgres wire protocol, locked in `deno/deno.lock`) — it reaches
plain Postgres, Supabase direct (5432), and the pooler (6543).

```sh
# 1. Database (scratch/example)
docker run -d --name bouncer-pg \
  -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=postgres \
  -p 5432:5432 postgres:16-alpine

# 2. Signing key (once). Seed → BOUNCER_SIGN_KEY for the aggregate;
#    public key → the app's SnapshotSource.EMBEDDED_PUBKEY, shipped in an
#    app release.
./bouncer-server genkey

# 3. One-time init: creates the database, tables and least-privilege roles
./bouncer-server initdb \
  -db postgres://postgres:postgres@127.0.0.1:5432/postgres \
  -db-name bouncer \
  -writer-pass '…strong…' -reader-pass '…strong…'

# 4. Serve the API (24/7)
cd deno
BOUNCER_DB=postgres://bouncer_writer:…@127.0.0.1:5432/bouncer \
BOUNCER_SALT='…secret…' BOUNCER_IP_SALT='…secret…' \
deno run -A main.ts serve

# 5. Nightly (cron): build + sign the snapshot, stored in Postgres
BOUNCER_DB=postgres://bouncer_reader:…@127.0.0.1:5432/bouncer \
BOUNCER_SIGN_KEY=<seed-hex> \
deno run -A main.ts aggregate

# 6. Verify any snapshot (URL or local file)
./bouncer-server verify -src http://127.0.0.1:8480/snapshot/latest -key <public-hex>
```

Every flag has an environment fallback. Runtime: `BOUNCER_DB`,
`BOUNCER_AGGREGATE_DB`, `BOUNCER_SCHEMA`, `BOUNCER_SALT`,
`BOUNCER_IP_SALT`, `BOUNCER_SIGN_KEY`, `BOUNCER_AGGREGATE_SECRET`,
`BOUNCER_TRUST_PROXY`, `BOUNCER_PORT`.
Ops: `BOUNCER_ADMIN_DSN`, `BOUNCER_DBNAME`, `BOUNCER_NO_CREATE_DB`,
`BOUNCER_WRITER_PASS`, `BOUNCER_READER_PASS`, `BOUNCER_SNAP_URL`.

## Deploying to Supabase

The default deployment: everything lives in one Supabase project — Postgres
holds the data, an Edge Function (Deno) runs the whole runtime. No second
host, no disk state: snapshots are rows, not files.

Two Supabase constraints shape the commands:

- **One database per project** (the `postgres` DB; no `CREATE DATABASE`).
  `initdb -no-create-db` deploys into a schema `bouncer` inside it instead,
  and the runtime gets `BOUNCER_SCHEMA=bouncer` (it prefixes every table
  reference, so it never depends on `search_path`). Bonus: PostgREST only
  serves the `public` schema, so `bouncer` is invisible to Supabase's REST
  API.
- **The `postgres` role is a superuser**, so `initdb` creates the
  least-privilege roles as usual. If role creation is ever refused, paste
  `schema.sql` into the SQL editor and run the two
  `ALTER ROLE … WITH LOGIN PASSWORD …` statements there.

```
1. Create a project (Dashboard). Note the project ref and the direct
   connection string (Settings → Database).

2. ./bouncer-server genkey   (once)
   seed → BOUNCER_SIGN_KEY secret; public key → the app's
   SnapshotSource.EMBEDDED_PUBKEY, shipped in an app release.

3. One-time init, from a machine that can reach the DB (direct, TLS):
   ./bouncer-server initdb \
     -db "postgresql://postgres:<project-password>@db.<ref>.supabase.co:5432/postgres?sslmode=require" \
     -no-create-db -db-name bouncer \
     -writer-pass '…strong…' -reader-pass '…strong…'

4. Create the edge function (Dashboard → Edge Functions → New, or
   `supabase functions new bouncer`) from server/deno/. On a fresh clone
   first run `deno install` in server/deno/ — it materializes the locked
   npm dependencies (node_modules is gitignored; deno.lock is the source
   of truth).
   Secrets (Dashboard → Edge Functions → Secrets):
     BOUNCER_DB   = pooler DSN for bouncer_writer
                    postgresql://bouncer_writer.<ref>:<writer-pass>@<pooler-host>:6543/postgres?sslmode=require
                    (the driver speaks plain Postgres wire protocol, so both
                    the pooler on 6543 and a direct 5432 DSN work)
     BOUNCER_AGGREGATE_DB = pooler DSN for bouncer_reader
                    postgresql://bouncer_reader.<ref>:<reader-pass>@<pooler-host>:6543/postgres?sslmode=require
                    (one isolate serves the write endpoints AND the cron
                     /aggregate — the two roles can't share a DSN, so the
                     aggregate path gets its own)
     BOUNCER_SCHEMA        = bouncer
     BOUNCER_SALT          = a fresh random secret
     BOUNCER_IP_SALT       = a fresh random secret
     BOUNCER_SIGN_KEY      = the genkey seed
     BOUNCER_AGGREGATE_SECRET = a fresh random secret

5. Nightly aggregate: Dashboard → Cron Jobs → schedule e.g. "0 3 * * *"
   calling the function's `POST /aggregate` with header
   Authorization: Bearer <BOUNCER_AGGREGATE_SECRET>.

6. Point the app at it: Settings → Community reports → server URL
   https://<ref>.supabase.co/functions/v1/bouncer
```

The function URL is the whole surface: the app fetches
`<url>/snapshot/latest` and posts `<url>/report`; the web form lives at
`<url>/`.

Pooler notes (as of Dec 2026, current Supabase docs):

- **Pooler host** is `aws-[INDEX]-[REGION].pooler.supabase.com`, where
  `[INDEX]` is a pooler-cluster index, *not* derivable from the region or
  the project ref. Copy it from the dashboard: Connect → Transaction
  pooler.
- **Pooler usernames** differ from direct connections: the shared pooler
  takes `<role>.<project-ref>` (e.g. `bouncer_writer.<ref>`), plain
  `postgres` only for direct/dedicated.
- **Transaction mode (6543) has no prepared statements and no session
  state**, so the code never uses named statements or `SET` — queries are
  unnamed parameterized ones and the schema is baked into every statement
  (see `db.ts`). The edge runtime (Deno) supports TCP, so `npm:pg` works
  as-is.
- **The gateway strips `/functions/v1`** before a request reaches the
  isolate: public `/functions/v1/<fn>/x` arrives as `/<fn>/x`. The router
  compensates via `$SUPABASE_FUNCTION_SLUG` (routing strips the slug,
  generated links use the full public mount).

Caveat: the free plan **pauses the project after a week without database
activity**. The nightly cron connects to the database, so the project stays
awake; if you skip the cron the database can sleep until the next connection.

## Endpoints

| Method & path | Purpose |
|---|---|
| `POST /report` | `{"number","token","client"}` — the app's report action. 202 accepted, 200+`dedup` already counted, 429 capped, 400 malformed. |
| `GET /report?number=` | Public view: count, first/last seen, last 20 timestamps. |
| `GET /` / `GET /number/{n}` | Anonymous web reporting + browse (cookie token, same pipeline). |
| `POST /report-form` | The web form's target (cookie token, 303 redirect). |
| `GET /snapshot/latest` | Latest snapshot; `X-Sig` carries the ECDSA P-256 signature (base64 ASN.1 DER) over the exact bytes, `X-Version`/`ETag` the version. `If-None-Match` → 304. |
| `GET /snapshot/<v>.json` / `.sig` | A specific historical version (immutable). |
| `POST /aggregate` | Rebuild + sign the snapshot. On the edge function it is gated by `BOUNCER_AGGREGATE_SECRET` (unset → 404); self-hosted it is the `aggregate` CLI. |
| `GET /healthz` | `{ok, reports, numbers}`. |

## Threat model, honestly

- Sybil attacks are **best-effort**: a determined attacker can mint many
  tokens from many IPs. Caps and the sybil filter bound the damage; the raw
  log stays truthful. The label is "suspected spam" — it never auto-blocks a
  real contact, which is the app's hard rule.
- The signing seed is a single point of trust for snapshot authenticity.
  Keep it off-box (a Supabase secret, not in the repo); rotate by shipping
  the new public key in an app release.
- Rate limits are counted from the append-only log, so they are durable and
  restart-proof — unlike an in-memory counter. The one nuance: a flood of
  *retries of an already-stored report* yields no-op 200s and adds no rows,
  so it is intentionally not counted; it is cheap and leaves no data.
  The per-token DB caps and the nightly sybil policy are the durable line.
