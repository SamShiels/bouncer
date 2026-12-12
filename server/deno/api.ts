// HTTP API: routing, the shared report pipeline, JSON endpoints, and the
// authenticated aggregate trigger. Ported from api.go — same routes,
// same response codes and bodies, same pipeline order.

import {
  type Store,
  newStore,
  hashID,
  insertReport,
  dedupExists,
  tokenDistinct24h,
  ipCount,
  reportView,
  totals,
  top,
} from "./db.ts";
import { buildSnapshot } from "./snapshot.ts";
import {
  home,
  numberPage,
  ensureBrtCookie,
  brtRaw,
  formNumber,
  queryEscape,
  handleSnapshot,
  htmlResponse,
  textError,
} from "./web.ts";

export interface Config {
  // serve path: the writer DSN. aggregate path: BOUNCER_AGGREGATE_DB
  // (reader DSN) or BOUNCER_DB — see loadConfig for the resolution order.
  db: string;
  aggregateDb: string;
  schema: string;
  salt: string;
  ipSalt: string;
  signKey: string;
  aggregateSecret: string;
  trustProxy: boolean;
  port: number;
}

function envOr(env: string, def: string): string {
  const v = Deno.env.get(env);
  return v !== undefined && v !== "" ? v : def;
}

function envOrBool(env: string, def: boolean): boolean {
  const v = Deno.env.get(env);
  if (v === undefined || v === "") return def;
  switch (v) {
    case "1":
    case "true":
    case "yes":
      return true;
    case "0":
    case "false":
    case "no":
      return false;
  }
  return def;
}

// loadConfig reads the env contract. Go defaults: serve uses the writer
// role, the aggregate job the reader role; the TS default DSNs follow
// that. BOUNCER_AGGREGATE_DB is an addition to the Go contract: one
// edge function serves both the writer endpoints and the cron-triggered
// aggregate, and the two roles cannot share a DSN — so the aggregate
// path (CLI and /aggregate) resolves BOUNCER_AGGREGATE_DB, falling back
// to BOUNCER_DB (self-host: set BOUNCER_DB to the reader and it works
// exactly like the Go CLI).
export function loadConfig(): Config {
  return {
    db: envOr("BOUNCER_DB", "postgres://bouncer_writer@127.0.0.1:5432/bouncer"),
    aggregateDb: envOr("BOUNCER_AGGREGATE_DB", ""),
    schema: envOr("BOUNCER_SCHEMA", ""),
    salt: envOr("BOUNCER_SALT", ""),
    ipSalt: envOr("BOUNCER_IP_SALT", ""),
    signKey: envOr("BOUNCER_SIGN_KEY", ""),
    aggregateSecret: envOr("BOUNCER_AGGREGATE_SECRET", ""),
    trustProxy: envOrBool("BOUNCER_TRUST_PROXY", false),
    port: Number(envOr("BOUNCER_PORT", "8480")),
  };
}

const numberRe = /^[0-9]{5,15}$/;
const tokenRe = /^[A-Za-z0-9_-]{8,128}$/;
const maxPerIPMinute = 10;
const maxPerIPDay = 100;
const maxTokenPerDay = 25;
const maxBodyBytes = 1024;

// normalizeNumber trims whitespace and strips one leading "+" (Go's
// TrimSpace + TrimPrefix).
function normalizeNumber(s: string): string {
  const t = s.trim();
  return t.startsWith("+") ? t.slice(1) : t;
}

// ServedRequest: Deno.serve attaches request.info.peerAddr at runtime;
// the standard Request type has no such member.
type ServedRequest = Request & {
  info?: { peerAddr?: { hostname?: string; port?: number; transport?: string } };
};

// clientIP resolves the reporter's address. With BOUNCER_TRUST_PROXY the
// first X-Forwarded-For entry wins (behind a reverse proxy); otherwise
// the peer address of the connection. Edge isolates have no listener,
// so when there is no peer address the first XFF entry (set by the
// Supabase gateway) is used rather than collapsing every request into
// one bucket.
function clientIP(req: Request, trustProxy: boolean): string {
  const xff = req.headers.get("x-forwarded-for");
  const firstXFF = xff !== null ? xff.split(",")[0].trim() : "";
  if (trustProxy && firstXFF !== "") return firstXFF;
  const peer = (req as ServedRequest).info?.peerAddr?.hostname;
  if (peer !== undefined && peer !== "") return peer;
  return firstXFF;
}

type Outcome =
  | { kind: "ok" }
  | { kind: "dup" }
  | { kind: "rate" }
  | { kind: "token" }
  | { kind: "bad"; message: string };

// record is the shared report pipeline for the JSON API and the web
// form, in the same order as Go: validate → per-IP caps → dedup →
// per-token daily cap → insert.
async function record(st: Store, cfg: Config, ip: string, token: string, number: string, client: string): Promise<Outcome> {
  if (!numberRe.test(number)) return { kind: "bad", message: "number must be 5-15 digits" };
  if (!tokenRe.test(token)) return { kind: "bad", message: "missing or invalid token" };

  const iph = await hashID(cfg.ipSalt, ip);
  // Per-IP caps, computed from the append-only log itself (replacing
  // Go's in-memory limiter, which an edge function cannot keep):
  // two indexed counts over (ip_hash, created_at). Counting stored rows,
  // "existing >= cap" is exactly Go's increment-then-compare — the 11th
  // POST in a minute sees the 10 stored rows and is rejected. Go used a
  // calendar-day window; the rolling day window is strictly tighter at
  // boundaries. A dedup-retry flood only produces no-op 200s and adds
  // no rows, so it is intentionally not counted.
  if ((await ipCount(st, iph, "1 minute")) >= maxPerIPMinute) return { kind: "rate" };
  if ((await ipCount(st, iph, "1 day")) >= maxPerIPDay) return { kind: "rate" };

  const th = await hashID(cfg.salt, token);
  if (await dedupExists(st, th, number)) return { kind: "dup" };
  if ((await tokenDistinct24h(st, th)) >= maxTokenPerDay) return { kind: "token" };

  await insertReport(st, number, th, iph, client);
  return { kind: "ok" };
}

function outcomeMessage(o: Outcome): string {
  switch (o.kind) {
    case "rate":
      return "rate limit exceeded, try again later";
    case "token":
      return "daily report limit reached for this device";
    case "bad":
      return o.message;
    default:
      return "";
  }
}

// reportJSON maps a pipeline outcome to the API response:
// 202 accepted, 200 idempotent dedup, 429 rate/token, 400 validation.
function reportResponse(o: Outcome): Response {
  switch (o.kind) {
    case "ok":
      return writeJSON(202, { ok: true });
    case "dup":
      return writeJSON(200, { ok: true, dedup: true });
    case "rate":
      return textError(429, outcomeMessage(o));
    case "token":
      return textError(429, outcomeMessage(o));
    case "bad":
      return textError(400, o.message);
  }
}

// writeJSON mirrors Go's json.Encoder: compact JSON plus a trailing
// newline, application/json.
function writeJSON(status: number, v: unknown): Response {
  return new Response(JSON.stringify(v) + "\n", { status, headers: { "Content-Type": "application/json" } });
}

// writerStore is opened once per process and shared by all write-side
// endpoints (the edge function is long-lived, like the Go server).
let writerStore: Store | null = null;

export function getWriterStore(cfg: Config): Store {
  if (writerStore === null) writerStore = newStore(cfg.db, cfg.schema);
  return writerStore;
}

// serveEnvError reports a missing required env for the write-side
// endpoints, using Go's startup error text.
function serveEnvError(cfg: Config): string | null {
  if (cfg.salt === "" || cfg.ipSalt === "") {
    return "-salt and -ip-salt (or BOUNCER_SALT / BOUNCER_IP_SALT) are required";
  }
  return null;
}

function dbError(): Response {
  return textError(500, "db error");
}

async function handleReport(req: Request, cfg: Config): Promise<Response> {
  try {
    const st = getWriterStore(cfg);
    const body = new Uint8Array(await req.arrayBuffer());
    if (body.length > maxBodyBytes) return textError(413, "body too large");
    let p: unknown;
    try {
      p = JSON.parse(new TextDecoder().decode(body));
    } catch {
      return textError(400, "bad JSON");
    }
    // Go's unmarshal of a JSON array into the struct fails; null is a
    // no-op (zero values). Mirror both: arrays are "bad JSON", null is
    // treated as an empty object.
    if (Array.isArray(p)) return textError(400, "bad JSON");
    const o = (p === null ? {} : p) as { number?: unknown; token?: unknown; client?: unknown };
    // Go's unmarshal fails only when a field is PRESENT with a non-string
    // type; a missing or JSON-null field is a zero value (""). Mirror
    // exactly, so type mismatches are "bad JSON" but absent fields flow
    // into record() and get the specific validation message.
    const asStr = (v: unknown) => (v === undefined || v === null ? "" : v);
    const num = asStr(o.number);
    const tok = asStr(o.token);
    const cli = asStr(o.client);
    if (typeof num !== "string" || typeof tok !== "string" || typeof cli !== "string") {
      return textError(400, "bad JSON");
    }
    const out = await record(st, cfg, clientIP(req, cfg.trustProxy), tok.trim(), normalizeNumber(num), cli);
    return reportResponse(out);
  } catch {
    return dbError();
  }
}

async function handleReportView(cfg: Config, url: URL): Promise<Response> {
  try {
    const st = getWriterStore(cfg);
    const number = normalizeNumber(url.searchParams.get("number") ?? "");
    if (!numberRe.test(number)) return textError(400, "number must be 5-15 digits");
    const v = await reportView(st, number);
    // Map keys marshal alphabetically in Go; the field set and values are
    // what the app relies on. first_seen/last_seen/recent are unix
    // seconds; they are omitted entirely when count is 0.
    const out: Record<string, unknown> = { number, count: v.count };
    if (v.count > 0) {
      out.first_seen = Math.floor(v.first!.getTime() / 1000);
      out.last_seen = Math.floor(v.last!.getTime() / 1000);
      out.recent = v.recent.map((t) => Math.floor(t.getTime() / 1000));
    }
    return writeJSON(200, out);
  } catch {
    return dbError();
  }
}

async function handleHealth(cfg: Config): Promise<Response> {
  try {
    const st = getWriterStore(cfg);
    const t = await totals(st);
    return writeJSON(200, { ok: true, reports: t.reports, numbers: t.numbers });
  } catch {
    return dbError();
  }
}

async function handleHome(req: Request, cfg: Config, url: URL, mountDir: string): Promise<Response> {
  try {
    const st = getWriterStore(cfg);
    const t = await totals(st);
    const top20 = await top(st, 20);
    // Like Go: the home page mints the brt cookie and flashes the msg=
    // query value (the 303 redirect target of the report form).
    return htmlResponse(
      home({ total: t.reports, numbers: t.numbers, top: top20, msg: url.searchParams.get("msg") ?? "", mountDir }),
      ensureBrtCookie(req),
    );
  } catch {
    return dbError();
  }
}

async function handleNumberPage(req: Request, cfg: Config, url: URL, number: string, mountDir: string): Promise<Response> {
  try {
    const st = getWriterStore(cfg);
    // Go normalizes the path value the same way as the report endpoints.
    const n = normalizeNumber(number);
    if (!numberRe.test(n)) return textError(400, "number must be 5-15 digits");
    const v = await reportView(st, n);
    return htmlResponse(
      numberPage({ number: n, view: v, msg: url.searchParams.get("msg") ?? "", mountDir }),
      ensureBrtCookie(req),
    );
  } catch {
    return dbError();
  }
}

async function handleWebReport(req: Request, cfg: Config, mountDir: string): Promise<Response> {
  try {
    const st = getWriterStore(cfg);
    // Go records under the raw cookie value from the request (a tampered
    // or absent token fails validation and flashes an error; the fresh
    // Set-Cookie takes effect from the next request) and mints the
    // cookie independently.
    const token = brtRaw(req);
    const setCookie = ensureBrtCookie(req);
    const number = normalizeNumber(await formNumber(req));
    const out = await record(st, cfg, clientIP(req, cfg.trustProxy), token, number, "bouncer-web/1");
    const headers = new Headers();
    if (setCookie !== null) headers.set("set-cookie", setCookie);
    // 303 + a flash message on the redirect target, mirroring Go.
    let location: string;
    if (out.kind === "dup") {
      location = `${mountDir}number/${encodeURIComponent(number)}?msg=already%20counted%20by%20you%20today`;
    } else if (out.kind === "ok") {
      location = `${mountDir}number/${encodeURIComponent(number)}`;
    } else {
      location = `${mountDir}?msg=${queryEscape(outcomeMessage(out))}`;
    }
    headers.set("location", location);
    return new Response(null, { status: 303, headers });
  } catch {
    return dbError();
  }
}

// handleAggregateEndpoint runs the aggregate job on demand. Hidden
// unless BOUNCER_AGGREGATE_SECRET is set; then it accepts
// "Authorization: Bearer <secret>" or "x-aggregate-secret: <secret>".
// It builds the snapshot with the READER DSN — the writer role has no
// INSERT grant on snapshots, so the job cannot run under it.
async function handleAggregateEndpoint(req: Request, cfg: Config): Promise<Response> {
  if (cfg.aggregateSecret === "") return textError(404, "404 page not found");
  const auth = req.headers.get("authorization") ?? "";
  const bearer = auth.startsWith("Bearer ") ? auth.slice("Bearer ".length).trim() : "";
  const xsecret = req.headers.get("x-aggregate-secret") ?? "";
  if (bearer !== cfg.aggregateSecret && xsecret !== cfg.aggregateSecret) {
    return textError(401, "unauthorized");
  }
  if (cfg.signKey === "") {
    return textError(500, "-key (or BOUNCER_SIGN_KEY) required — run 'genkey' first");
  }
  const st = newStore(cfg.aggregateDb !== "" ? cfg.aggregateDb : cfg.db, cfg.schema);
  try {
    const res = await buildSnapshot(st, cfg.signKey);
    return writeJSON(200, {
      ok: true,
      version: res.snapshot.version,
      numbers: res.snapshot.numbers.length,
      reports: res.included,
      raw: res.raw,
      bytes: res.bytes,
      appended: res.appended,
    });
  } catch (e) {
    return textError(500, e instanceof Error ? e.message : "db error");
  } finally {
    st.pool.end();
  }
}

// handleFetch is the single router used by both the self-hosted CLI and
// the Supabase edge function. On the edge the gateway strips
// /functions/v1 before the request reaches the isolate — a request to
// public /functions/v1/<fn>/x arrives as /<fn>/x (observed against a
// live deploy) — so routing strips the slug from
// $SUPABASE_FUNCTION_SLUG, while links are built with the full public
// mount (/functions/v1/<fn>/) so the browser lands back in the gateway.
// Self-hosted: no prefix, or a reverse proxy that preserves
// /functions/v1/<fn>.
export async function handleFetch(req: Request, cfg: Config): Promise<Response> {
  try {
    const url = new URL(req.url);
    const raw = url.pathname;
    let stripped: string;
    let mountDir: string;
    const slug = Deno.env.get("SUPABASE_FUNCTION_SLUG") ?? "";
    if (slug !== "") {
      const pref = "/" + slug;
      stripped = raw === pref || raw === pref + "/" ? "/" : raw.startsWith(pref + "/") ? raw.slice(pref.length) : raw;
      mountDir = "/functions/v1/" + slug + "/";
    } else {
      stripped = raw.replace(/^\/functions\/v1\/[^/]+/, "");
      const mount = stripped === raw ? "" : raw.slice(0, raw.length - stripped.length);
      mountDir = mount === "" ? "/" : mount + "/";
    }
    const method = req.method;

    if (method === "POST" && stripped === "/report") {
      const envErr = serveEnvError(cfg);
      if (envErr) return textError(500, envErr);
      return await handleReport(req, cfg);
    }
    if (method === "GET" && stripped === "/report") {
      const envErr = serveEnvError(cfg);
      if (envErr) return textError(500, envErr);
      return await handleReportView(cfg, url);
    }
    if (method === "GET" && stripped === "/healthz") {
      const envErr = serveEnvError(cfg);
      if (envErr) return textError(500, envErr);
      return await handleHealth(cfg);
    }
    if (method === "GET" && stripped === "/") {
      const envErr = serveEnvError(cfg);
      if (envErr) return textError(500, envErr);
      return await handleHome(req, cfg, url, mountDir);
    }
    if (method === "GET" && stripped.startsWith("/number/")) {
      const n = stripped.slice("/number/".length);
      if (n === "" || n.includes("/")) return textError(404, "404 page not found");
      const envErr = serveEnvError(cfg);
      if (envErr) return textError(500, envErr);
      return await handleNumberPage(req, cfg, url, n, mountDir);
    }
    if (method === "POST" && stripped === "/report-form") {
      const envErr = serveEnvError(cfg);
      if (envErr) return textError(500, envErr);
      return await handleWebReport(req, cfg, mountDir);
    }
    if (method === "GET" && stripped.startsWith("/snapshot/")) {
      const rest = stripped.slice("/snapshot/".length);
      if (rest.includes("/")) return textError(404, "404 page not found");
      try {
        const st = getWriterStore(cfg);
        return await handleSnapshot(st, req, rest);
      } catch {
        return dbError();
      }
    }
    if (method === "POST" && stripped === "/aggregate") {
      return await handleAggregateEndpoint(req, cfg);
    }
    // Go's default mux 404 body.
    return textError(404, "404 page not found");
  } catch {
    return textError(500, "internal error");
  }
}
