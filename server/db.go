package main

import (
	"database/sql"
	_ "embed"
	"fmt"
	"net/url"
	"time"

	_ "github.com/jackc/pgx/v5/stdlib"
)

//go:embed schema.sql
var schema string

func openDB(dsn string) (*sql.DB, error) {
	db, err := sql.Open("pgx", dsn)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(4)
	if err := db.Ping(); err != nil {
		db.Close()
		return nil, fmt.Errorf("connect: %w", err)
	}
	return db, nil
}

// withSchema returns dsn with the server-side search_path pinned to schema,
// so the unqualified table names in this code resolve to <schema>.tables.
// An empty schema returns the DSN unchanged (tables in the default path).
func withSchema(dsn, schema string) (string, error) {
	if schema == "" {
		return dsn, nil
	}
	if !identRe.MatchString(schema) {
		return "", fmt.Errorf("schema must match [A-Za-z0-9_]+")
	}
	u, err := url.Parse(dsn)
	if err != nil {
		return "", err
	}
	q := u.Query()
	q.Set("options", "-c search_path="+schema)
	u.RawQuery = q.Encode()
	return u.String(), nil
}

// store wraps the database. The API uses it as the writer role, the
// aggregate job as the reader role — same code, least privilege.
type store struct{ db *sql.DB }

func newStore(dsn string) (*store, error) {
	db, err := openDB(dsn)
	if err != nil {
		return nil, err
	}
	return &store{db: db}, nil
}

type reportView struct {
	Count  int
	First  time.Time
	Last   time.Time
	Recent []time.Time
}

type topRow struct {
	Number string
	Count  int
	Last   time.Time
}

// insertReport adds a raw report. Fails at the database level for
// non-conforming numbers (the CHECK constraint), which is deliberate:
// the raw log never stores garbage.
func (s *store) insertReport(number, token, ipHash, client string) error {
	_, err := s.db.Exec(
		`INSERT INTO reports (number, token, ip_hash, client) VALUES ($1, $2, $3, $4)`,
		number, token, ipHash, client)
	return err
}

// dedupExists reports whether this token already reported this number in
// the last 24 h. Retries and re-reports are then idempotent no-ops.
func (s *store) dedupExists(token, number string) (bool, error) {
	var one int
	err := s.db.QueryRow(
		`SELECT 1 FROM reports
		 WHERE token = $1 AND number = $2
		   AND created_at > now() - interval '24 hours'
		 LIMIT 1`, token, number).Scan(&one)
	if err == sql.ErrNoRows {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	return true, nil
}

// tokenDistinct24h counts how many distinct numbers this token has
// reported in the last 24 h — the per-reporter daily cap.
func (s *store) tokenDistinct24h(token string) (int, error) {
	var n int
	err := s.db.QueryRow(
		`SELECT count(DISTINCT number) FROM reports
		 WHERE token = $1 AND created_at > now() - interval '24 hours'`,
		token).Scan(&n)
	return n, err
}

func (s *store) reportView(number string) (*reportView, error) {
	var n int
	if err := s.db.QueryRow(
		`SELECT count(*) FROM reports WHERE number = $1`, number).Scan(&n); err != nil {
		return nil, err
	}
	v := &reportView{Count: n}
	if n == 0 {
		return v, nil // min()/max() over zero rows would be NULL
	}
	if err := s.db.QueryRow(
		`SELECT min(created_at), max(created_at) FROM reports WHERE number = $1`,
		number).Scan(&v.First, &v.Last); err != nil {
		return nil, err
	}
	rows, err := s.db.Query(
		`SELECT created_at FROM reports WHERE number = $1 ORDER BY created_at DESC LIMIT 20`,
		number)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var t time.Time
		if err := rows.Scan(&t); err != nil {
			return nil, err
		}
		v.Recent = append(v.Recent, t)
	}
	return v, rows.Err()
}

func (s *store) totals() (reports, numbers int, err error) {
	err = s.db.QueryRow(`SELECT count(*), count(DISTINCT number) FROM reports`).
		Scan(&reports, &numbers)
	return
}

func (s *store) top(n int) ([]topRow, error) {
	rows, err := s.db.Query(
		`SELECT number, count(*), max(created_at) FROM reports
		 GROUP BY number ORDER BY count(*) DESC, number LIMIT $1`, n)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []topRow
	for rows.Next() {
		var t topRow
		if err := rows.Scan(&t.Number, &t.Count, &t.Last); err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}
