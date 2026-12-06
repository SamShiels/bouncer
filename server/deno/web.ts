// HTML pages and snapshot serving. Ported from web.go: same markup,
// same escaping, same cookie pipeline, same 304/ETag behavior.

import { type Store, type ReportView, type TopRow, type SnapshotRow, latestSnapshot, snapshotByVersion } from "./db.ts";

// esc HTML-escapes user-supplied values (report numbers, flash messages)
// before they reach a template.
function esc(s: string): string {
  return s.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replaceAll('"', "&#34;").replaceAll("'", "&#39;");
}

// fmtTimeShort renders "2 Jan 15:04" in UTC.
const months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
export function fmtTimeShort(t: Date): string {
  return `${t.getUTCDate()} ${months[t.getUTCMonth()]} ${String(t.getUTCHours()).padStart(2, "0")}:${String(t.getUTCMinutes()).padStart(2, "0")}`;
}

export const pageStyle = `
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
`;

function page(title: string, body: string): string {
  return `<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${esc(title)}</title><style>${pageStyle}</style></head>
<body>
${body}
</body></html>`;
}

// mountDir is the function's root as a directory: "/" when self-hosted,
// or the Supabase edge mount (e.g. "/functions/v1/bouncer/") when the
// handler is a deployed function. Every URL the pages or redirects
// produce is built from it, so links resolve inside the function under
// both deployments.
export interface HomeData {
  total: number;
  numbers: number;
  top: TopRow[];
  msg: string;
  mountDir: string;
}

// home renders the top-20 table and the report form.
export function home(d: HomeData): string {
  let rows = "";
  if (d.top.length > 0) {
    for (const r of d.top) {
      rows += `\n<tr><td><a href="${d.mountDir}number/${esc(r.number)}">${esc(r.number)}</a></td><td>${r.count}</td><td>${fmtTimeShort(r.last)}</td></tr>`;
    }
  } else {
    rows = `\n<tr><td colspan="3" class="sub">no reports yet — be the first</td></tr>`;
  }
  let msg = "";
  if (d.msg !== "") msg = `\n<p class="msg">${esc(d.msg)}</p>`;
  return page(
    "Bouncer — community reports",
    `<h1>Bouncer · community reports</h1>
<p class="sub">${d.total} reports on ${d.numbers} numbers. Reports are append-only: they can never be deleted.</p>
${msg}
<table><tr><th>number</th><th>reports</th><th>last seen</th></tr>
${rows}
</table>
<form method="post" action="${d.mountDir}report-form">
<input name="number" placeholder="e.g. 27812345678" required pattern="[0-9+\\s]{5,16}" autofocus>
<button>Report a number</button>
</form>
<p class="sub">Reporting stores the number plus a random token this browser minted — no account, no name, no device identifiers. One report per number per day per token.</p>`,
  );
}

export interface NumberPageData {
  number: string;
  view: ReportView;
  msg: string;
  mountDir: string;
}

// numberPage renders a single number's report history (last 20).
export function numberPage(d: NumberPageData): string {
  let msg = "";
  if (d.msg !== "") msg = `\n<p class="msg">${esc(d.msg)}</p>`;
  let main: string;
  if (d.view.count > 0) {
    let rows = "";
    for (const t of d.view.recent) {
      rows += `\n<tr><td>${fmtTimeShort(t)}</td></tr>`;
    }
    main = `<p>${d.view.count} reports · first seen ${fmtTimeShort(d.view.first!)} · last seen ${fmtTimeShort(d.view.last!)}</p>
<table><tr><th>reported at</th></tr>
${rows}
</table>`;
  } else {
    main = `<p class="sub">No reports for this number.</p>`;
  }
  return page(
    `Bouncer — ${d.number}`,
    `<h1>Number ${esc(d.number)}</h1>
${msg}
${main}
<p><a href="${d.mountDir}">&larr; all reports</a></p>`,
  );
}

// tokenRe is the token alphabet; it is also the validity test for an
// existing cookie.
export const tokenRe = /^[A-Za-z0-9_-]{8,128}$/;

// brtRaw returns the raw brt cookie value ("" when absent), WITHOUT
// validation — the web reporter records under exactly what the browser
// sent (Go reads r.Cookie("brt") the same way), so a tampered cookie
// fails token validation in the pipeline and flashes an error instead of
// silently reporting under a new identity.
export function brtRaw(req: Request): string {
  const cookie = req.headers.get("cookie") ?? "";
  for (const part of cookie.split(";")) {
    const i = part.indexOf("=");
    if (i > 0 && part.slice(0, i).trim() === "brt") return part.slice(i + 1).trim();
  }
  return "";
}

// ensureBrtCookie mints the browser's anonymous token (the web equivalent
// of the app's self-minted UUID): 16 random bytes, one year, HttpOnly.
// Returns the Set-Cookie header to emit, or null when the request already
// carries a valid token.
export function ensureBrtCookie(req: Request): string | null {
  const v = brtRaw(req);
  if (v !== "" && tokenRe.test(v)) return null;
  const b = new Uint8Array(16);
  crypto.getRandomValues(b);
  let hex = "";
  for (const x of b) hex += x.toString(16).padStart(2, "0");
  return `brt=${hex}; Path=/; Max-Age=31536000; HttpOnly; SameSite=Lax`;
}

// formNumber extracts the first "number" value from an urlencoded form
// body (Go's FormValue: only POST with a urlencoded body; "+" → space).
export async function formNumber(req: Request): Promise<string> {
  const ct = req.headers.get("content-type") ?? "";
  if (!ct.includes("application/x-www-form-urlencoded")) return "";
  const body = await req.text();
  for (const kv of body.split("&")) {
    if (kv.startsWith("number=")) {
      return kv.slice("number=".length).replace(/\+/g, " ");
    }
  }
  return "";
}

// queryEscape mirrors Go's url.QueryEscape: spaces become "+", and
// everything outside A-Za-z0-9-._~ is percent-encoded — used for the
// ?msg= flash values in web-form redirects.
export function queryEscape(s: string): string {
  const out: string[] = [];
  const b = new TextEncoder().encode(s);
  for (const x of b) {
    if (
      (x >= 0x41 && x <= 0x5a) || (x >= 0x61 && x <= 0x7a) ||
      x === 0x2d || x === 0x2e || x === 0x5f || x === 0x7e
    ) {
      out.push(String.fromCharCode(x));
    } else if (x === 0x20) {
      out.push("+");
    } else {
      out.push(`%${x.toString(16).toUpperCase().padStart(2, "0")}`);
    }
  }
  return out.join("");
}

export function htmlResponse(body: string, setCookie: string | null): Response {
  const headers = new Headers({ "Content-Type": "text/html; charset=utf-8" });
  if (setCookie !== null) headers.set("set-cookie", setCookie);
  return new Response(body, { headers });
}

const snapFileRe = /^[0-9a-z.\-]+$/;

// handleSnapshot serves snapshot files from the snapshots table:
//   /snapshot/latest(.json)   — newest row
//   /snapshot/<version>.json  — historical payload (exact bytes)
//   /snapshot/<version>.sig   — signature sidecar (base64 + newline)
//   anything else             — 404 (there is no key.pub endpoint; the
//   public key is the genkey output the app ships embedded)
export async function handleSnapshot(st: Store, req: Request, file: string): Promise<Response> {
  if (file === "" || !snapFileRe.test(file) || file.includes("..")) {
    return textError(404, "not found");
  }

  if (file === "latest" || file === "latest.json") {
    const row = await latestSnapshot(st);
    if (!row) return textError(503, "no snapshot yet — run the aggregate job");
    return serveSnapshot(req, row);
  }

  if (file.endsWith(".json")) {
    const row = await snapshotByVersion(st, file.slice(0, -".json".length));
    if (!row) return textError(404, "404 page not found");
    return new Response(row.payload, { headers: { "Content-Type": "application/json" } });
  }
  if (file.endsWith(".sig")) {
    const row = await snapshotByVersion(st, file.slice(0, -".sig".length));
    if (!row) return textError(404, "404 page not found");
    // Go served .sig files with a trailing newline; keep the bytes
    // identical so curl -o downloads verify unchanged.
    return new Response(row.sig + "\n", { headers: { "Content-Type": "text/plain; charset=utf-8" } });
  }
  return textError(404, "not found");
}

// serveSnapshot applies the caching contract: a versioned ETag, a long
// public max-age, and 304 on If-None-Match. The 304 carries only the
// ETag and cache headers (Go: set both, then WriteHeader(304)).
function serveSnapshot(req: Request, row: SnapshotRow): Response {
  const etag = `"${row.version}"`;
  const inm = req.headers.get("if-none-match") ?? "";
  if (inm !== "" && (inm.includes(etag) || inm === row.version)) {
    return new Response(null, {
      status: 304,
      headers: { ETag: etag, "Cache-Control": "public, max-age=3600" },
    });
  }
  return new Response(row.payload, {
    headers: {
      "Content-Type": "application/json",
      "X-Sig": row.sig.trim(),
      "X-Version": row.version,
      ETag: etag,
      "Cache-Control": "public, max-age=3600",
    },
  });
}

// textError mirrors Go's http.Error: plain text with a trailing newline.
export function textError(status: number, msg: string): Response {
  return new Response(msg + "\n", { status, headers: { "Content-Type": "text/plain; charset=utf-8" } });
}
