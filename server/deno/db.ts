// Database layer: one least-privilege role per process, append-only log.
//
// Driver note (deviation from the original spec): the spec named
// @neondatabase/serverless, but every published version of that driver
// speaks only to Neon's WebSocket/HTTP endpoints — a plain `postgres://`
// DSN is rewritten into an `https://api.<host>/sql` HTTP call (exact
// error observed: "Error connecting to database: Invalid URL:
// 'https://api.0.0.1/sql'") — so it can reach neither a self-hosted
// Postgres nor a Supabase pooler DSN. node-postgres (npm:pg) is used
// instead: it speaks the plain Postgres wire protocol over TCP, which
// works against both self-hosted Postgres and the Supabase pooler.
// The rest of the port is driver-agnostic.

import pg from "pg";
import type { Pool } from "pg";

export const identRe = /^[A-Za-z0-9_]+$/;

// store wraps the database. The API uses it as the writer role, the
// aggregate job as the reader role — same code, least privilege.
export interface Store {
  pool: Pool;
  // Schema prefix for every table identifier. Identifier prefixing (not
  // SET search_path) is deliberate: transaction-mode pgbouncer (Supabase
  // pooler) does not preserve session GUCs, so the path must be baked
  // into the SQL. Empty schema = the DSN's default search_path.
  T: string;
}

export function newStore(dsn: string, schema: string): Store {
  if (schema !== "" && !identRe.test(schema)) {
    throw new Error("schema must match [A-Za-z0-9_]+");
  }
  // max: 4 mirrors the Go server's SetMaxOpenConns(4).
  return { pool: new pg.Pool({ connectionString: dsn, max: 4 }), T: schema !== "" ? schema + "." : "" };
}

// hashID is the one-way step: the database stores sha256(salt + ":" + id),
// never the token or IP itself, and the salt never leaves the server.
export async function hashID(salt: string, id: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(salt + ":" + id));
  return bytesToHex(new Uint8Array(digest));
}

export function bytesToHex(b: Uint8Array): string {
  let out = "";
  for (const x of b) out += x.toString(16).padStart(2, "0");
  return out;
}

export function hexToBytes(s: string): Uint8Array {
  if (s.length % 2 !== 0) throw new Error("hex string has odd length");
  const out = new Uint8Array(s.length / 2);
  for (let i = 0; i < out.length; i++) {
    const v = parseInt(s.slice(i * 2, i * 2 + 2), 16);
    if (Number.isNaN(v)) throw new Error("invalid hex");
    out[i] = v;
  }
  return out;
}

export function bufToB64(b: Uint8Array): string {
  let s = "";
  for (let i = 0; i < b.length; i += 0x8000) {
    s += String.fromCharCode(...b.subarray(i, i + 0x8000));
  }
  return btoa(s);
}

// int8 arrives as a string over the wire; count values are small enough
// that Number is exact.
function count(rows: { [k: string]: unknown }[], col: string): number {
  return Number(rows[0][col]);
}

// insertReport adds a raw report. Fails at the database level for
// non-conforming numbers (the CHECK constraint), which is deliberate:
// the raw log never stores garbage.
export async function insertReport(st: Store, number: string, token: string, ipHash: string, client: string): Promise<void> {
  await st.pool.query(
    `INSERT INTO ${st.T}reports (number, token, ip_hash, client) VALUES ($1, $2, $3, $4)`,
    [number, token, ipHash, client],
  );
}

// dedupExists reports whether this token already reported this number in
// the last 24 h. Retries and re-reports are then idempotent no-ops.
export async function dedupExists(st: Store, token: string, number: string): Promise<boolean> {
  const r = await st.pool.query(
    `SELECT 1 FROM ${st.T}reports
     WHERE token = $1 AND number = $2
       AND created_at > now() - interval '24 hours'
     LIMIT 1`,
    [token, number],
  );
  return (r.rowCount ?? 0) > 0;
}

// tokenDistinct24h counts how many distinct numbers this token has
// reported in the last 24 h — the per-reporter daily cap.
export async function tokenDistinct24h(st: Store, token: string): Promise<number> {
  const r = await st.pool.query(
    `SELECT count(DISTINCT number) FROM ${st.T}reports
     WHERE token = $1 AND created_at > now() - interval '24 hours'`,
    [token],
  );
  return count(r.rows, "count");
}

// ipCount counts this IP's reports in a rolling window ('1 minute' /
// '1 day'), served by the (ip_hash, created_at) index.
export async function ipCount(st: Store, ipHash: string, window: string): Promise<number> {
  const r = await st.pool.query(
    `SELECT count(*) FROM ${st.T}reports
     WHERE ip_hash = $1 AND created_at > now() - interval '${window}'`,
    [ipHash],
  );
  return count(r.rows, "count");
}

export interface ReportView {
  count: number;
  first?: Date;
  last?: Date;
  recent: Date[];
}

export async function reportView(st: Store, number: string): Promise<ReportView> {
  const c = await st.pool.query(`SELECT count(*) FROM ${st.T}reports WHERE number = $1`, [number]);
  const n = count(c.rows, "count");
  if (n === 0) {
    return { count: 0, recent: [] }; // min()/max() over zero rows would be NULL
  }
  const m = await st.pool.query(
    `SELECT min(created_at) AS mn, max(created_at) AS mx FROM ${st.T}reports WHERE number = $1`,
    [number],
  );
  const rec = await st.pool.query(
    `SELECT created_at FROM ${st.T}reports WHERE number = $1 ORDER BY created_at DESC LIMIT 20`,
    [number],
  );
  return {
    count: n,
    first: m.rows[0].mn as Date,
    last: m.rows[0].mx as Date,
    recent: rec.rows.map((r) => r.created_at as Date),
  };
}

export async function totals(st: Store): Promise<{ reports: number; numbers: number }> {
  // Postgres labels both count(*) and count(DISTINCT x) as "count", and
  // the pg driver collapses duplicate column names into one row key —
  // alias so both values survive.
  const r = await st.pool.query(`SELECT count(*) AS total, count(DISTINCT number) AS nums FROM ${st.T}reports`);
  return { reports: Number(r.rows[0].total), numbers: Number(r.rows[0].nums) };
}

export interface TopRow {
  number: string;
  count: number;
  last: Date;
}

export async function top(st: Store, n: number): Promise<TopRow[]> {
  const r = await st.pool.query(
    `SELECT number, count(*), max(created_at) FROM ${st.T}reports
     GROUP BY number ORDER BY count(*) DESC, number LIMIT $1`,
    [n],
  );
  return r.rows.map((row) => ({ number: row.number as string, count: Number(row.count), last: row.max as Date }));
}

export interface SnapshotRow {
  version: string;
  generated: string;
  payload: string;
  sig: string;
}

// insertSnapshot appends a signed snapshot. It returns true when a new
// row was added and false when the version already existed.
//
// Idempotency comes from the UNIQUE(version) constraint, NOT from
// ON CONFLICT: Postgres requires SELECT on the table to probe the
// conflict-arbiter index, but the reader role has INSERT-only on
// snapshots (the grants are the least-privilege design — the writer
// serves snapshots, the reader appends them). A plain INSERT therefore
// hits the unique constraint on a re-run with an unchanged version and
// the 23505 violation IS the no-op.
export async function insertSnapshot(st: Store, row: SnapshotRow): Promise<boolean> {
  try {
    await st.pool.query(
      `INSERT INTO ${st.T}snapshots (version, generated, payload, sig) VALUES ($1, $2, $3, $4)`,
      [row.version, row.generated, row.payload, row.sig],
    );
    return true;
  } catch (e) {
    if (e instanceof Error && "code" in e && (e as { code?: unknown }).code === "23505") {
      return false;
    }
    throw e;
  }
}

// latestSnapshot returns the most recent snapshot row, or null.
export async function latestSnapshot(st: Store): Promise<SnapshotRow | null> {
  const r = await st.pool.query(
    `SELECT version, generated, payload, sig FROM ${st.T}snapshots ORDER BY id DESC LIMIT 1`,
  );
  if (r.rows.length === 0) return null;
  const row = r.rows[0];
  return {
    version: row.version as string,
    generated: (row.generated as Date).toISOString().replace(/\.\d{3}Z$/, "Z"),
    payload: row.payload as string,
    sig: row.sig as string,
  };
}

export async function snapshotByVersion(st: Store, version: string): Promise<{ payload: string; sig: string } | null> {
  const r = await st.pool.query(`SELECT payload, sig FROM ${st.T}snapshots WHERE version = $1`, [version]);
  if (r.rows.length === 0) return null;
  return { payload: r.rows[0].payload as string, sig: r.rows[0].sig as string };
}
