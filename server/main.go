// bouncer-server: the Bouncer community report database.
//
// Raw reports are append-only by construction: the API connects as a
// Postgres role granted INSERT and SELECT only, and the aggregate job as a
// role granted SELECT only. No report can ever be updated or deleted.
//
// Identity: reporters (the Android app, web browsers) present a random
// token they minted themselves — no account, no device identifiers. The
// server stores only sha256(salt || token) and sha256(salt || ip).
//
// Raw vs derived: the reports table is an immutable audit log. The nightly
// aggregate turns it into a signed, versioned JSON snapshot (policy:
// emergency numbers excluded, sybil floods dropped) which the app consumes.
//
// Commands:
//
//	initdb     create the database, tables and least-privilege roles
//	serve      run the HTTP API (report, view, snapshot)
//	aggregate  build the signed nightly snapshot
//	verify     verify a snapshot's signature
//	genkey     print a new P-256 signing keypair (hex)
package main

import (
	"flag"
	"fmt"
	"log"
	"os"
)

func main() {
	log.SetFlags(0)
	cmd := "serve"
	var args []string
	if len(os.Args) > 1 {
		cmd = os.Args[1]
		args = os.Args[2:]
	}
	var err error
	switch cmd {
	case "initdb":
		err = cmdInitDB(args)
	case "serve":
		err = cmdServe(args)
	case "aggregate":
		err = cmdAggregate(args)
	case "verify":
		err = cmdVerify(args)
	case "genkey":
		err = cmdGenKey()
	default:
		fmt.Println(`bouncer-server: community report database (append-only)

usage: bouncer-server <command> [flags]

  initdb     create the database, tables and least-privilege roles
  serve      run the HTTP API (report, view, snapshot)
  aggregate  build the signed nightly snapshot
  verify     verify a snapshot's signature
  genkey     print a new P-256 signing keypair (hex)`)
		return
	}
	if err != nil {
		log.Fatalf("bouncer-server: %v", err)
	}
}

func newFlagSet(name string) *flag.FlagSet {
	return flag.NewFlagSet(name, flag.ExitOnError)
}

func envOr(env, def string) string {
	if v := os.Getenv(env); v != "" {
		return v
	}
	return def
}

func envOrBool(env string, def bool) bool {
	if v := os.Getenv(env); v != "" {
		switch v {
		case "1", "true", "yes":
			return true
		case "0", "false", "no":
			return false
		}
	}
	return def
}
