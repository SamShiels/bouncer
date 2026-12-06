// bouncer-server is the ops toolkit for the Bouncer community report
// database. The runtime itself (the report API, the web form, the snapshot
// builder and signer) is the Deno/TypeScript program in deno/ — it runs as
// a Supabase Edge Function or self-hosted via `deno run -A main.ts serve`,
// see README.md.
//
// This static Go binary does the one-shot and offline jobs:
//
//	initdb     create the database (or a schema in one), the tables, and the
//	           least-privilege writer/reader roles with the given passwords;
//	           prints the resulting DSNs
//	genkey     print a new P-256 signing keypair (seed -> BOUNCER_SIGN_KEY,
//	           public key -> the app's embedded key)
//	verify     check a snapshot's ECDSA (SHA-256, P-256) signature, from a
//	           URL or a local file
package main

import (
	"flag"
	"fmt"
	"os"
)

func main() {
	if len(os.Args) < 2 {
		usage()
		os.Exit(2)
	}
	var err error
	switch os.Args[1] {
	case "initdb":
		err = cmdInitDB(os.Args[2:])
	case "genkey":
		err = cmdGenKey()
	case "verify":
		err = cmdVerify(os.Args[2:])
	case "help", "-h", "--help":
		usage()
		return
	default:
		fmt.Fprintf(os.Stderr, "unknown command: %s\n\n", os.Args[1])
		usage()
		os.Exit(2)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "bouncer-server:", err)
		os.Exit(1)
	}
}

func usage() {
	fmt.Print(`bouncer-server — ops toolkit for the Bouncer community report database

usage:
  bouncer-server initdb   [flags]   one-shot DDL: database (or a schema inside
                                     the DSN's database), tables, least-privilege
                                     roles with the given passwords
  bouncer-server genkey               new P-256 signing keypair (seed + public)
  bouncer-server verify   [flags]   check a snapshot signature (URL or file)

The runtime (report API, web form, snapshot build + sign) is deno/ —
see server/README.md.

initdb flags:
  -db                postgres admin DSN
  -db-name           database name (default bouncer)
  -no-create-db      deploy as a schema (named -db-name) inside the DSN's
                     database instead of creating one (single-database hosts)
  -writer-pass       password for the bouncer_writer role
  -reader-pass       password for the bouncer_reader role

verify flags:
  -src               snapshot URL or local file (pair with a .sig sidecar)
  -key               P-256 public key, hex (genkey output)
`)
}

// newFlagSet gives each command its own flag set with a clean usage
// message and no shared state between subcommands.
func newFlagSet(name string) *flag.FlagSet {
	return flag.NewFlagSet(name, flag.ExitOnError)
}

// envOr returns the environment variable or a default.
func envOr(env, def string) string {
	if v := os.Getenv(env); v != "" {
		return v
	}
	return def
}

// envOrBool parses a boolean env var ("1"/"true"/"yes", "0"/"false"/"no").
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
