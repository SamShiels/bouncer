-- Bouncer community report database — schema
--
-- Append-only by construction. Two least-privilege roles:
--   bouncer_writer  INSERT + SELECT  (the API: inserts reports, reads for dedup/limits)
--   bouncer_reader  SELECT           (the aggregate job: reads only)
-- Neither role can UPDATE or DELETE anything. The guarantee lives in the
-- grants, not in application code: even a fully compromised API process
-- cannot modify or erase history.

CREATE TABLE IF NOT EXISTS reports (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- Normalized international digits (E.164, 5-15). The check gate also
    -- keeps short codes (112, 911, 999) out of the raw log: they can never
    -- be spam. 5-digit SA emergency numbers (10111 …) still get in and are
    -- excluded by policy in the aggregate job instead.
    number     TEXT NOT NULL CHECK (number ~ '^[0-9]{5,15}$'),
    -- sha256(token_salt || client_token); the raw token is never stored,
    -- so the database cannot be turned back into device identities.
    token      TEXT NOT NULL,
    -- sha256(ip_salt || client_ip); secondary anti-flood signal, never raw.
    ip_hash    TEXT,
    -- Reporting client, e.g. "bouncer/0.3.0" or "bouncer-web/1".
    client     TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS reports_number_idx ON reports (number, created_at);
CREATE INDEX IF NOT EXISTS reports_token_idx  ON reports (token, created_at);
CREATE INDEX IF NOT EXISTS reports_ip_idx     ON reports (ip_hash, created_at);

DO $$ BEGIN CREATE ROLE bouncer_writer; EXCEPTION WHEN duplicate_object THEN NULL; END $$;
DO $$ BEGIN CREATE ROLE bouncer_reader; EXCEPTION WHEN duplicate_object THEN NULL; END $$;

GRANT INSERT, SELECT ON reports TO bouncer_writer;
GRANT USAGE ON SEQUENCE reports_id_seq TO bouncer_writer;
GRANT SELECT ON reports TO bouncer_reader;
