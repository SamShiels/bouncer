# Bouncer

An Android app for stopping spam calls, built for use in **South Africa**.
It is a local-first alternative to Truecaller: no account, no cloud, no
analytics, works offline from first install.

## How blocking works

Android lets the user designate up to one app as the **call screening**
app (Android 11+) and one app as the **call redirection** app (Android 7+).
Onboarding is four pages — the cover, the keys, the community list opt-in,
and the summary — and Bouncer asks for both roles, plus an optional
"display over other apps" permission, on the keys page:

- **Call screening** — every incoming call is handed to the app with ~2
  seconds to answer. Bouncer runs an in-memory lookup (no database,
  no network on this path) and either
  - *rejects* the call (`setRejectCall(true)`), or
  - *silences* it (`setSilenceCall(true)`): it connects without ringing and
    you decide from the notification.

  A community-matched call can also be a third state — **warn**: it rings
  as usual, but while it rings a card floats over the dialer showing how
  many times the community has reported the number. What a community match
  does is a Colophon setting: **warn** (the default — never blocks),
  **block above** a report count you choose, or **block all** reported
  numbers. A community block carries its own reason, "Community block
  (N community reports)", distinct from "Your block list".
- **Call redirection** — with "silent forward" enabled, blocked calls are
  forwarded to a number you choose (usually your voicemail) so the phone
  never rings.

If a role is not granted, the app degrades gracefully: the block list, log
and settings keep working, but nothing is actually blocked.

The **Ledger** tab logs every call the phone receives — blocked, silenced,
rang, or unknown (no handle) — with the verdict that applied, plus any
outbound call Bouncer forwarded to voicemail, so you can audit what the
app saw.

## Verdict rules (in order)

1. **Emergency floor** — 112, 10111, 10128, 10177, 10133, 10122 (SA), 911,
   999 and similar are *never* blocked, whatever any list says.
2. **Your block list** — numbers you added yourself always win.
3. **Temporary allow** — a 24 h exemption (from a notification action or the
   log screen) beats downloaded data and rules, but loses to your block list.
   This is the escape hatch for false positives.
4. **Spam database** — exact match on full international digits. No prefix
   or wildcard matching on feed data, so a partially known number can never
   block a real person.
5. **Premium-rate rule** (toggleable) — the deliberate prefix rule: South
   African premium-rate ranges from the ICASA Numbering Plan (2016
   amendment): all of 087 (0870–0879), 091, 092.

Incoming handles are normalised to candidate digit forms (`tel:`, `+`,
`0027…`, SA national `0XX…`, etc.) and matched exactly against each.

Block-list and temporary-allow entries are stored in full international
form (`+27 87 123 4567` → `27871234567`): the app converts whatever you
type using the selected country (settings, else SIM, else phone language)
at save time. Rows stored in national form (`087…`) by earlier versions
are rewritten to international form on the next start, so the block list,
notifications and log all show the same number.

## Data sources

**The honest picture for South Africa (October 2026):** there is no public
South-Africa-specific spam-number database. Truecaller has measured
~17.5 billion SA spam calls in H1 2026, but its data is proprietary. The
largest public DB, [CallShield](https://github.com/SysAdminDoc/CallShield),
is MIT-licensed but built from US FCC/FTC complaint data — its 51k+ entries
contain **zero +27 numbers**. Bouncer therefore layers:

| Layer | What it catches in SA | How it updates |
|---|---|---|
| CallShield community DB | International scammers who dial SA numbers; 51k+ entries, US-centric, bundled at build (v55, 51 MB JSON) | 512-byte Range version check; full download only when the version changes; streamed parse, flat memory |
| Bouncer community snapshot (opt-in, default off) | Numbers the community has reported, with report counts. By default it warns during the call (a card over the dialer with the count) and labels “Suspected spam (N community reports)” — it never blocks; the Colophon can set it to block (above a count, or all) | Nightly signed snapshot (ECDSA P-256; the public key is embedded in the app); If-None-Match check, full fetch only when the version changes |
| Your feeds (URLs) | Any community list you add — a gist or raw URL serving a text or JSON list of numbers | ETag/Last-Modified version check; a feed may be `http://` or `https://` |
| Premium-rate rule | SA toll/premium ranges (087, 091, 092) — the genuinely local built-in | Static, from the ICASA numbering plan |
| Your block list | Whatever you add yourself | Instant, offline |

> For marketing calls, the NCC's National Opt-Out Registry (live since
> October 2026) is the consumer route — it stops registered numbers from
> dialling you, but it is an opt-out registry, not a spam-number list, so it
> complements rather than replaces this app.

## Spam feeds (Pi-hole style)

The **Feeds** tab manages the block lists:

- Two built-in rows — **CallShield community DB** (live-syncs) and
  **Bouncer community reports** (opt-in, signed snapshot) — plus one row
  per feed you add. Each row shows the number count, the last synced
  version, and the last sync error if one happened.
- **The community row is different**: by default it only warns during the
  call and labels it — it never blocks; letting it block is a Colophon
  setting. It is off by default; the switch on the row (or on the
  onboarding page) toggles it any time, and a “How the community list
  works” card under the row explains the hashing and links to the
  open-source database.
- **Add a feed** with any URL serving a text list (one number per line) or
  a JSON array of numbers, e.g. a GitHub gist. Feeds may be `http://` or
  `https://` — the app declares `usesCleartextTraffic` because community
  lists commonly live on plain-http hosts. All traffic is outbound fetches
  of URLs you explicitly add; nothing is ever sent — except one small POST
  per reported call, if you opt in to community reports.
- **Toggle a list off** and its numbers stop blocking immediately, but the
  rows are kept in the database — switching it back on works instantly and
  offline, no re-download. Toggling a user feed on also requests a sync.
- **Remove a feed** (trash icon, confirmed) deletes its config and purges
  every row it contributed, then rebuilds the in-memory set.
- **Sync now** force-runs the sync for every enabled feed.

Version checking never downloads the list twice: CallShield is checked with
a 512-byte `Range` request (the JSON head carries `"version": N`); if the
host ignores Range it falls back to `HEAD` (ETag/Last-Modified); if both
fail the full GET reports its own version from the same body/headers it
already downloaded. User feeds use the response's ETag, else
Last-Modified. The community snapshot is checked with `If-None-Match`; a
304 costs a few dozen bytes and no signature verification.

## Privacy

- All data (block list, call log — every received call — feed cache,
  settings) lives in a local Room database. `allowBackup=false`.
- Network traffic is outbound HTTPS/HTTP to the feed URLs — plus, only if
  you opt in to community reports: one small POST per reported call (the
  number, a salted hash of a random per-app token, and a salted hash of
  your IP; the raw token and IP never reach the database) and an inbound
  fetch of the nightly signed snapshot, which the app verifies against its
  embedded public key before use.
- The warn-mode card is drawn by a foreground service (type `shortService`,
  3-minute cap) that lives only for the length of the ring; it uses no
  network. The
  "display over other apps" permission is optional — without it the
  warning is a notification only.
- No account, no telemetry, no analytics, no ads.

## Building

```bash
# Prereqs: JDK 17, Android SDK (platform 35, build-tools 35), Gradle 8.14
echo "sdk.dir=/path/to/android-sdk" > local.properties
export JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

Release builds crash in `lintVital` on this toolchain: AGP 8.7.3's bundled
lint cannot parse Kotlin 2.0.21's analysis API ("Found class
KaCallableMemberCall, but interface was expected"). Pre-existing, independent
of app code. Work around with `./gradlew :app:assembleRelease -x
lintVitalRelease` (unsigned APK — no signing config is defined yet), or bump
AGP to a Kotlin-2.0-compatible release.

### Testing on the emulator

One-time setup (needs `/dev/kvm` for a usable boot; ~4 GB for the system
image). Your user must be able to open it — on Ubuntu the group is empty by
default: `sudo usermod -aG kvm $USER` (then `sg kvm -c 'emulator ...'` from
existing sessions), or `sudo chmod 666 /dev/kvm` until reboot. Without KVM
the emulator falls back to software emulation and a full boot takes
15–60+ min.

```bash
export JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk
export PATH=$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator
sdkmanager "emulator" "system-images;android-35;google_apis;x86_64"
avdmanager create avd -n Bouncer -k "system-images;android-35;google_apis;x86_64" -d pixel_7
```

Then, per session:

```bash
emulator -avd Bouncer -no-window -no-audio -no-boot-anim -memory 4096 &
adb wait-for-device && adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.sam.bouncer android.permission.POST_NOTIFICATIONS
# Full role names are required; the short ROLE_* constant names fail:
adb shell cmd role add-role-holder android.app.role.CALL_SCREENING com.sam.bouncer
adb shell cmd role add-role-holder android.app.role.CALL_REDIRECTION com.sam.bouncer
adb shell am start -n com.sam.bouncer/.ui.MainActivity
```

Simulating calls and reading state (headless, no vision needed):

```bash
adb emu gsm call 0871234567     # premium-rate number -> blocked + notification
adb emu gsm call 112           # emergency -> always rings
adb logcat -s ScreenCall        # "blocked <number> (<reason>)" per blocked call
adb shell dumpsys telecom | grep -A2 "Ringing calls:"   # call still ringing?
adb shell cmd telecom cleanup-stuck-calls               # after a crashed screening
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml  # UI text/states
adb exec-out screencap -p > shot.png
```

The role grant fails with "not qualified … missing RequiredComponent" if the
service is missing its `android.telecom.CallScreeningService` /
`CallRedirectionService` intent-filter (see `AndroidManifest.xml`).

### Simulating calls on a real device

`adb emu gsm call` only exists in the emulator's modem. On a physical phone
the only true incoming call is a real call (a second phone, or a VoIP line
that dials out). For everything the *app* decides, a debug build ships a
simulator that runs the identical pipeline (`verdict → log → block
notification`) without a real call:

```bash
# debug APK installed; any number, in any form:
adb shell am start -n com.sam.bouncer/.call.CallSimulator --es number 0871234567    # premium rule -> blocked
adb shell am start -n com.sam.bouncer/.call.CallSimulator --es number +27111234567  # international form
adb shell am start -n com.sam.bouncer/.call.CallSimulator --es number 112           # emergency -> rings
adb logcat -s ScreenCall   # "sim: <number> verdict=… screening_role=… notifications=…"
```

The simulator also reports the two states that most often make blocking
invisible on a real device (see checklist below) and posts the same
notification the service would — its "Permit 24 h" / "Block permanently"
actions apply real state, so use a number you don't expect calls from. It
never writes a row to the call log.

What it does *not* test is Android's own hand-off — Telecom binding the
screening service and actually cutting the call — which only a real call (or
the emulator) exercises. Simulator verifies your decision and visibility; a
real call verifies the OS wiring. The class and its manifest entry live in
the `debug` source set; release APKs contain neither.

### "It didn't seem to block" on a real phone — checklist

Each step maps to a silent failure mode; run in order:

1. **Role actually held?** Most common cause — the grant is a separate
   system dialog that's easy to skip, and OS updates can drop it.
   ```bash
   adb shell cmd role list-holders android.app.role.CALL_SCREENING     # must print com.sam.bouncer
   adb shell cmd role list-holders android.app.role.CALL_REDIRECTION
   ```
   Or re-run the role request from in-app onboarding. On devices below
   Android 11 the screening role doesn't exist — only redirection (silent
   forward) can protect there.
2. **Notifications granted?** (Android 13+) With `POST_NOTIFICATIONS`
   denied, a blocked call is still cut off and still lands in the Ledger —
   only the "Blocked: …" notification is skipped (a line in logcat says so,
   tag `Notifier`). Bouncer checks the permission before posting, so a
   denied permission never crashes it.
   ```bash
   adb shell dumpsys package com.sam.bouncer | grep POST_NOTIFICATIONS    # granted=true
   ```
3. **Is the number even in a list?** A random personal number is *supposed*
   to ring: feed data matches exact stored digits only, and the premium rule
   covers just 087/091/092. The simulator's verdict line tells you which
   rule fired — or that none did.
4. **OEM interference.** Some vendor builds report the role as held yet never
   invoke the service (or bury it behind their own caller-ID/call-blocking
   settings). Proof is logcat during a *real* call: if `ScreenCall` logs
   nothing while the role is held, the OEM is swallowing the callback. The
   same ROMs kill background processes (MIUI most aggressively), so every
   call cold-starts the app and the first call after a kill may just ring;
   on those devices Bouncer shows a "Keeping Bouncer alive" card in
   Settings with the exact toggles (autostart, battery, recent apps,
   notifications).
5. **Stale build or stale data?** Local ↔ international matching landed in
   0.2.0. If the installed APK predates it, a national-form entry (`087…`)
   will not match a call arriving as `+27…`:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
   On the next start the app rewrites legacy national-form block-list rows
   to international form, so the block list, the block notification and the
   log all show the same number.

## Regenerating the bundled seed

`app/src/main/assets/spam_seed.json` is generated by
`scripts/make_seed.py`, which downloads the CallShield JSON (MIT license)
and compacts it into parallel `numbers`/`types`/`reports` arrays (~1.4 MB):

```bash
python3 scripts/make_seed.py            # re-download + regenerate
python3 scripts/make_seed.py dump.json  # regenerate from a local copy
```

On first launch the app loads any bundled seed missing from the database
(idempotent, keyed on the per-origin row count), so CallShield is usable
offline from the first install. The earlier bundled South African list was
replaced by the community report server's signed snapshot (fetched live);
the app purges legacy `sa` rows on start.

## Attribution

- **CallShield** — community spam-number database, MIT license, by
  SysAdminDoc. Derived from public US FCC/FTC complaint data, PhoneBlock and
  community reports. https://github.com/SysAdminDoc/CallShield
- **ICASA** — South African numbering plan (2016 amendment) for the
  premium-rate NDC ranges (087, 091, 092).
- **NCC** — National Opt-Out Registry reference (consumer opt-out).

## Project layout

```
app/src/main/java/com/sam/bouncer/
  BouncerApp.kt          wiring, channels, first-run seeds, meta helpers
  call/ScreenCallService.kt  CallScreeningService: reject/silence/warn/pass, logs every call
  call/RedirectService.kt    CallRedirectionService: silent forward
  call/Notifier.kt           blocked-call notification + action receiver
  call/WarningService.kt     warn tier: foreground service + overlay card over the dialer
  data/SpamStore.kt          in-memory verdict engine (the hot path)
  data/FeedManager.kt        add/remove/toggle feeds, per-origin purge
  data/NumberNormalizer.kt   handle → candidate digit forms, emergency set
  data/PrefixRules.kt        SA premium-rate NDC rule
  data/SettingsRepo.kt       settings blob (Moshi) in the meta table
  data/SyncWorker.kt         WorkManager periodic + on-demand feed sync
  data/sources/SpamSource.kt CallShieldSource, UrlSource, SeedLoader, fetcher seam
  data/sources/SnapshotSource.kt signed community snapshot (304 check, verify)
  data/Community.kt          report POST (number, salted-hashed token)
  crypto/SnapshotVerifier.kt ECDSA P-256 verification of snapshot signatures
  ui/…                       Compose/Material3 screens
  ui/onboarding/OnboardingScreen.kt  four pages: cover, keys, community opt-in, done
  ui/community/CommunityInfo.kt      shared explainer (onboarding + Sources)
  ui/community/WarningCard.kt        the overlay card (count, block / permit / dismiss)
  ui/feeds/FeedsScreen.kt    feed management (add, toggle, remove, sync now)
app/src/test/java/…          JVM unit tests (normalizer, rules, store, sources, feeds)
scripts/make_seed.py         CallShield seed generator
server/                      community report database (append-only)
  schema.sql                 reports + snapshots tables, least-privilege roles (the append-only guarantee)
  main.go                    local tooling: initdb / genkey / verify
  deno/                      the deployed port: one Supabase edge function
    main.ts                  entry point (edge + local dev server)
    api.ts                   routing + report pipeline (validate, rate-limit, dedup, insert)
    snapshot.ts              signed nightly snapshot + sybil policy
    web.ts                   anonymous web reporting + snapshot serving
  README.md                  security model, deployment (Supabase), threat model
```

One deliberate deviation from stock WorkManager: its androidx.startup
ContentProvider initializer and boot-reschedule receiver are removed from
the merged manifest (see `AndroidManifest.xml`), so WorkManager
initialization — a known source of OEM crashes on background-killed apps —
no longer runs unguarded on the main thread at process start; it happens
on the app's guarded startup path instead. After a reboot, scheduled work
resumes on the next JobScheduler run or app launch instead of a
BOOT_COMPLETED wake.
