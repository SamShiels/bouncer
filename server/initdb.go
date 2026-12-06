package main

import (
	"database/sql"
	"errors"
	"fmt"
	"log"
	"net/url"
	"regexp"
	"strings"
)

var identRe = regexp.MustCompile(`^[A-Za-z0-9_]+$`)

// cmdInitDB creates the database (from a superuser DSN), applies the schema
// (tables, indexes, roles, grants) and sets the role passwords — so they
// are never in the committed SQL file. With -no-create-db it deploys the
// schema <db-name> inside the DSN's current database instead (hosts that
// allow a single database only, such as Supabase).
func cmdInitDB(args []string) error {
	fs := newFlagSet("initdb")
	admin := fs.String("db", envOr("BOUNCER_ADMIN_DSN", "postgres://postgres@127.0.0.1:5432/postgres"),
		"DSN of a superuser, used once to create the database")
	name := fs.String("db-name", envOr("BOUNCER_DBNAME", "bouncer"), "database (or schema, with -no-create-db) name")
	noCreate := fs.Bool("no-create-db", envOrBool("BOUNCER_NO_CREATE_DB", false),
		"skip CREATE DATABASE: deploy schema <db-name> inside the DSN's current database (single-database hosts such as Supabase)")
	writerPass := fs.String("writer-pass", envOr("BOUNCER_WRITER_PASS", ""), "password for bouncer_writer (required)")
	readerPass := fs.String("reader-pass", envOr("BOUNCER_READER_PASS", ""), "password for bouncer_reader (required)")
	fs.Parse(args)
	if *writerPass == "" || *readerPass == "" {
		return errors.New("-writer-pass and -reader-pass are required")
	}
	if !identRe.MatchString(*name) {
		return errors.New("-db-name must match [A-Za-z0-9_]+")
	}

	adminDB, err := openDB(*admin)
	if err != nil {
		return err
	}
	defer adminDB.Close()

	var appDB *sql.DB
	if *noCreate {
		// Schema mode (Supabase: one database per project): everything is
		// deployed into schema <name> inside the DSN's current database.
		appDB = adminDB
	} else {
		var exists bool
		err = adminDB.QueryRow(`SELECT 1 FROM pg_database WHERE datname = $1`, *name).Scan(&exists)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if !exists {
			if _, err := adminDB.Exec(fmt.Sprintf(`CREATE DATABASE "%s"`, *name)); err != nil {
				return err
			}
			log.Printf("created database %s", *name)
		}
		// Re-point the same DSN at the new database.
		u, err := url.Parse(*admin)
		if err != nil {
			return err
		}
		u.Path = "/" + *name
		appDB, err = openDB(u.String())
		if err != nil {
			return err
		}
		defer appDB.Close()
	}

	// Multi-statement schema: tables, indexes, roles (no LOGIN), grants.
	schemaSQL := schema
	if *noCreate {
		// One Exec = one session, so the SET and the unqualified table
		// names resolve into the new schema.
		schemaSQL = fmt.Sprintf(`CREATE SCHEMA IF NOT EXISTS "%s";
SET search_path TO %s;
%s`, *name, *name, schema)
	}
	if _, err := appDB.Exec(schemaSQL); err != nil {
		return err
	}
	if *noCreate {
		if _, err := appDB.Exec(fmt.Sprintf(
			`GRANT USAGE ON SCHEMA "%s" TO bouncer_writer, bouncer_reader`, *name)); err != nil {
			return err
		}
	}
	// ALTER ROLE ... PASSWORD takes a string literal (grammar: PASSWORD
	// String), so the password is inlined with standard quote doubling —
	// safe because we control the quoting.
	if _, err := appDB.Exec(`ALTER ROLE bouncer_writer WITH LOGIN PASSWORD '` + strings.ReplaceAll(*writerPass, "'", "''") + `'`); err != nil {
		return err
	}
	if _, err := appDB.Exec(`ALTER ROLE bouncer_reader WITH LOGIN PASSWORD '` + strings.ReplaceAll(*readerPass, "'", "''") + `'`); err != nil {
		return err
	}
	if *noCreate {
		log.Printf("initdb done: schema %s in the DSN's database, roles bouncer_writer / bouncer_reader ready (append-only grants applied)", *name)
	} else {
		log.Printf("initdb done: db %s, roles bouncer_writer / bouncer_reader ready (append-only grants applied)", *name)
	}
	return nil
}
