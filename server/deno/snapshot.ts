// Snapshot aggregation: per-number aggregates over the last 30 days,
// signed, appended to the snapshots table, and served to clients.
//
// The payload is byte-deterministic for a given (rows, date): the Go
// aggregate and this one produce identical bytes for identical input,
// so a Go-produced snapshot re-verifies here and vice versa.
//
// Key loading and signing use node:crypto (OpenSSL) rather than
// WebCrypto: the WebCrypto spec has no raw format for EC *private* keys
// (JWK requires x/y, which must be derived from the seed first), while
// OpenSSL derives the public point from the scalar directly. Deno ships
// node:crypto in both self-hosted mode and the edge isolate. sign()
// emits ASN.1 DER — the same encoding Go's ecdsa.SignASN1 and Android's
// JCA "SHA256withECDSA" verifier expect, which is what makes the
// signature verifiable cross-language.

import { Buffer } from "node:buffer";
import { createECDH, createPrivateKey, sign as ecSign, type KeyObject } from "node:crypto";
import { type Store, totals, insertSnapshot, bytesToHex, bufToB64 } from "./db.ts";

// emergencyNumbers are excluded from snapshots. Kept in sync with
// app/lib/number_utils.dart (NumberNormalizer.EMERGENCY); the web/API
// paths intentionally do not filter them — snapshots only.
const emergencyNumbers = ["112", "911", "999", "10111", "10128", "10177", "10133", "10122"];

// Sybil caps: a token or IP reporting far more than a person could
// plausibly use is treated as automated noise and excluded wholesale.
const maxSybilToken = 100;
const maxSybilIP = 1000;

// aggregateSQL builds the snapshot view. Mirrors the Go query verbatim
// (with the schema prefix): sybil tokens/IPs are detected over the last
// 30 days, then every report whose token or IP is flagged is excluded
// from the per-number aggregates.
export function aggregateSQL(T: string): string {
  const inList = emergencyNumbers.join("','");
  return `
WITH bad_tokens AS (
    SELECT token FROM ${T}reports
    WHERE created_at > now() - interval '30 days'
    GROUP BY token HAVING count(*) > ${maxSybilToken}
),
bad_ips AS (
    SELECT ip_hash FROM ${T}reports
    WHERE created_at > now() - interval '30 days' AND ip_hash IS NOT NULL
    GROUP BY ip_hash HAVING count(*) > ${maxSybilIP}
)
SELECT r.number, count(*), min(r.created_at), max(r.created_at)
FROM ${T}reports r
LEFT JOIN bad_tokens bt ON bt.token = r.token
LEFT JOIN bad_ips bi ON bi.ip_hash = r.ip_hash
WHERE r.number NOT IN ('${inList}')
  AND bt.token IS NULL AND (r.ip_hash IS NULL OR bi.ip_hash IS NULL)
GROUP BY r.number
ORDER BY count(*) DESC, r.number`;
}

// Snapshot is the signed, versioned artifact clients consume. The
// parallel arrays (numbers[i] ↔ counts[i] ↔ first_seen[i] ↔ last_seen[i])
// keep the payload small and deterministic. There is deliberately no
// signature field in the JSON: the signature is a sidecar (X-Sig header
// or .sig file) over the exact bytes served, which is what makes it
// verifiable.
export interface Snapshot {
  version: string;
  generated: string;
  total_reports: number;
  numbers: string[];
  counts: number[];
  first_seen: number[];
  last_seen: number[];
}

const signKeyRe = /^[0-9a-fA-F]{64}$/;

// P-256 group order n; Go's ecdsa.ParseRawPrivateKey rejects scalars
// outside [1, n-1], so we do the same before OpenSSL sees them.
const p256N = 0xffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551n;

// loadSignKey turns Go's 64-hex genkey seed into a usable EC private key.
// ECDH recovers the public point from the scalar; createPrivateKey then
// accepts the JWK (d + x + y, all required). Any invalid seed fails the
// whole job — an aggregate must never run with a wrong key.
function loadSignKey(seedHex: string): KeyObject {
  if (!signKeyRe.test(seedHex)) {
    throw new Error("-key must be a hex P-256 seed (64 hex chars)");
  }
  if (BigInt("0x" + seedHex) < 1n || BigInt("0x" + seedHex) >= p256N) {
    throw new Error("-key: invalid P-256 seed: scalar out of range");
  }
  const ecdh = createECDH("prime256v1");
  ecdh.setPrivateKey(Buffer.from(seedHex, "hex"));
  const pub = ecdh.getPublicKey("hex", "uncompressed"); // 04 || x || y
  const b64u = (hex: string) =>
    Buffer.from(hex, "hex").toString("base64").replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
  return createPrivateKey({
    key: { kty: "EC", crv: "P-256", d: b64u(seedHex), x: b64u(pub.slice(2, 66)), y: b64u(pub.slice(66, 130)) } as never,
    format: "jwk",
  });
}

// buildSnapshot computes the aggregates, signs the payload, and appends
// it to the snapshots table. The caller must connect with the reader
// role.
//
// The version is date + a short hash of the content (not of the body,
// which would be circular: the body contains the version). A re-run on
// the same data yields the same version and is an idempotent no-op.
export async function buildSnapshot(
  st: Store,
  signKeyHex: string,
): Promise<{ snapshot: Snapshot; included: number; raw: number; bytes: number; appended: boolean }> {
  // loadSignKey validates the seed (hex shape + scalar range) like Go's
  // ecdsa.ParseRawPrivateKey; an invalid key fails the whole job.
  const key = loadSignKey(signKeyHex);

  // The generated timestamp is read first, like Go (time.Now() in the
  // struct initializer, before the query); the version date is read
  // again after the query — the two may straddle a second boundary.
  const generated = rfc3339(new Date());

  const rows = await st.pool.query(aggregateSQL(st.T));
  const numbers: string[] = [];
  const counts: number[] = [];
  const firstSeen: number[] = [];
  const lastSeen: number[] = [];
  for (const row of rows.rows) {
    numbers.push(row.number as string);
    counts.push(Number(row.count));
    firstSeen.push(Math.floor((row.min as Date).getTime() / 1000));
    lastSeen.push(Math.floor((row.max as Date).getTime() / 1000));
  }

  const t = await totals(st);

  // The version date comes from a second clock read, like Go's two
  // time.Now() calls — generated and version may straddle a midnight
  // boundary; the version is content-stable within a day.
  let acc = "";
  for (let i = 0; i < numbers.length; i++) {
    acc += `${numbers[i]}:${counts[i]}:${firstSeen[i]}:${lastSeen[i]};`;
  }
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(acc));
  const version = `${dateStr(new Date())}-${bytesToHex(new Uint8Array(digest)).slice(0, 8)}`;

  // Key order matches the Go struct order exactly; empty arrays
  // serialize as [] (the arrays are non-nil), never null.
  const snapshot: Snapshot = {
    version,
    generated,
    total_reports: t.reports,
    numbers,
    counts,
    first_seen: firstSeen,
    last_seen: lastSeen,
  };
  const body = JSON.stringify(snapshot);
  const bodyBytes = new TextEncoder().encode(body);

  // ECDSA P-256 over SHA-256(body); OpenSSL's output is ASN.1 DER (see
  // the file header for why node:crypto and how it matches Go/JCA).
  const sig = ecSign("sha256", Buffer.from(bodyBytes), key);

  // A re-run on the same data signs the same payload with a fresh random
  // k; the UNIQUE(version) constraint keeps the first row (23505 is the
  // no-op — see insertSnapshot).
  const appended = await insertSnapshot(st, { version, generated, payload: body, sig: bufToB64(new Uint8Array(sig)) });

  let included = 0;
  for (const c of counts) included += c;
  return { snapshot, included, raw: t.reports, bytes: bodyBytes.length, appended };
}

// rfc3339 renders UTC "2006-01-02T15:04:05Z" — Go's time.RFC3339 without
// the fractional seconds (toISOString adds them; strip them so the two
// implementations agree byte for byte).
export function rfc3339(t: Date): string {
  return t.toISOString().replace(/\.\d{3}Z$/, "Z");
}

export function dateStr(t: Date): string {
  return t.toISOString().slice(0, 10); // "2006-01-02" in UTC
}
