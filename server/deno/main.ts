// bouncer-server (Deno port) — community report database, append-only.
//
// Two entry points, one codebase:
//   • Supabase edge function: `export default { fetch }` below. The
//     isolate is long-lived; the writer pool is opened on first use.
//   • Self-hosted CLI: `deno run -A main.ts serve|aggregate`
//
// Driver note: the original spec named @neondatabase/serverless, but
// every published version of that driver speaks only to Neon's
// WebSocket/HTTP endpoints and cannot reach a plain `postgres://` DSN
// (observed: "Error connecting to database: Invalid URL:
// 'https://api.0.0.1/sql'") or a Supabase pooler. This port uses
// node-postgres (npm:pg), which speaks the plain Postgres wire protocol
// over TCP and reaches both deployments. See db.ts.
//
// Env contract (Go parity, plus one addition):
//   BOUNCER_DB                DSN. serve uses the writer role; the
//                             aggregate path prefers BOUNCER_AGGREGATE_DB
//                             (reader) and falls back to BOUNCER_DB — the
//                             addition exists because one edge isolate
//                             serves both roles' endpoints and the two
//                             cannot share a DSN.
//   BOUNCER_SCHEMA            schema prefix for table identifiers (default "")
//   BOUNCER_SALT              salt for sha256(salt + ":" + token)  [required, serve]
//   BOUNCER_IP_SALT           salt for sha256(salt + ":" + ip)     [required, serve]
//   BOUNCER_SIGN_KEY          64-hex P-256 seed (genkey output)    [required, aggregate]
//   BOUNCER_AGGREGATE_SECRET  enables POST /aggregate (hidden if unset)
//   BOUNCER_TRUST_PROXY       "1" → take the first X-Forwarded-For entry
//   BOUNCER_PORT              listen port for `serve` (default 8480)

import { newStore, type Store } from "./db.ts";
import { loadConfig, getWriterStore, handleFetch } from "./api.ts";
import { buildSnapshot } from "./snapshot.ts";

const cfg = loadConfig();

// Edge function entry point. No Deno.serve here: edge isolates have no
// listener, the runtime invokes fetch directly.
export default {
  fetch(req: Request): Promise<Response> {
    return handleFetch(req, cfg);
  },
};

function usage(): string {
  return `bouncer-deno: community report database (append-only)

usage: deno run -A main.ts <command>

  serve      run the HTTP API (report, view, snapshot)
  aggregate  build the signed nightly snapshot

env: BOUNCER_DB, BOUNCER_SCHEMA, BOUNCER_SALT, BOUNCER_IP_SALT,
     BOUNCER_SIGN_KEY, BOUNCER_AGGREGATE_DB, BOUNCER_AGGREGATE_SECRET,
     BOUNCER_TRUST_PROXY, BOUNCER_PORT`;
}

function errMsg(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}

if (import.meta.main) {
  // Go's bouncer-server defaults to `serve` with no arguments.
  const cmd = Deno.args[0] ?? "serve";

  if (cmd === "serve") {
    if (cfg.salt === "" || cfg.ipSalt === "") {
      console.error("-salt and -ip-salt (or BOUNCER_SALT / BOUNCER_IP_SALT) are required");
      Deno.exit(1);
    }
    let st: Store;
    try {
      // The cached module pool is shared with the exported fetch path,
      // so a process serves both from one connection pool.
      st = getWriterStore(cfg);
    } catch (e) {
      console.error(`db: ${errMsg(e)}`);
      Deno.exit(1);
    }
    // Ping so a bad DSN fails at startup, like Go's openDB.
    try {
      await st.pool.query("SELECT 1");
    } catch (e) {
      await st.pool.end();
      console.error(`db: ${errMsg(e)}`);
      Deno.exit(1);
    }
    // Go defaults the address to 127.0.0.1:8480; the env contract here
    // has BOUNCER_PORT only, so the host stays 127.0.0.1 (put a reverse
    // proxy in front for external access).
    const server = Deno.serve({ hostname: "127.0.0.1", port: cfg.port }, (req) => handleFetch(req, cfg));
    console.log(`bouncer-deno listening on 127.0.0.1:${cfg.port}`);
    const { promise: stopped, resolve } = Promise.withResolvers<void>();
    Deno.addSignalListener("SIGINT", () => {
      server.shutdown();
      server.finished.then(() => resolve());
    });
    await stopped;
    await st.pool.end();
  } else if (cmd === "aggregate") {
    if (cfg.signKey === "") {
      console.error("-key (or BOUNCER_SIGN_KEY) required — run 'genkey' first");
      Deno.exit(1);
    }
    let st: Store;
    try {
      st = newStore(cfg.aggregateDb !== "" ? cfg.aggregateDb : cfg.db, cfg.schema);
    } catch (e) {
      console.error(`aggregate: ${errMsg(e)}`);
      Deno.exit(1);
    }
    try {
      const res = await buildSnapshot(st, cfg.signKey);
      console.log(
        `snapshot ${res.snapshot.version}: ${res.snapshot.numbers.length} numbers, ` +
          `${res.included} reports in view (${res.raw} raw, ${res.raw - res.included} excluded by policy), ` +
          `${res.bytes} bytes`,
      );
    } catch (e) {
      console.error(`aggregate: ${errMsg(e)}`);
      Deno.exit(1);
    } finally {
      await st.pool.end();
    }
  } else {
    console.error(usage());
    Deno.exit(1);
  }
}
