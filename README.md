# Phone Shield

An Android app for stopping spam calls, built for use in **South Africa**.
It is a local-first alternative to Truecaller: no account, no cloud, no
analytics, works offline from first install.

## How blocking works

Android lets the user designate up to one app as the **call screening**
app (Android 11+) and one app as the **call redirection** app (Android 7+).
Phone Shield asks for both during onboarding:

- **Call screening** — every incoming call is handed to the app with ~2
  seconds to answer. Phone Shield runs an in-memory lookup (no database,
  no network on this path) and either
  - *rejects* the call (`setRejectCall(true)`), or
  - *silences* it (`setSilenceCall(true)`): it connects without ringing and
    you decide from the notification.
- **Call redirection** — with "silent forward" enabled, blocked calls are
  forwarded to a number you choose (usually your voicemail) so the phone
  never rings.

If a role is not granted, the app degrades gracefully: the block list, log
and settings keep working, but nothing is actually blocked.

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

## Data sources

**The honest picture for South Africa (October 2026):** there is no public
South-Africa-specific spam-number database. Truecaller has measured
~17.5 billion SA spam calls in H1 2026, but its data is proprietary. The
largest public DB, [CallShield](https://github.com/SysAdminDoc/CallShield),
is MIT-licensed but built from US FCC/FTC complaint data — its 51k+ entries
contain **zero +27 numbers**. PhoneShield therefore layers:

| Layer | What it catches in SA | How it updates |
|---|---|---|
| Bundled seed (offline) | International scammers who dial SA numbers (CallShield, v55, 51,368 numbers, bundled at build) | Re-verified against the live feed |
| CallShield community DB | Same, kept current | 512-byte Range version check; full ~51 MB download only when the version changes; streamed parse, flat memory |
| Custom feed (URL) | **Any future SA community list** — a gist or raw URL serving a text or JSON list of numbers | ETag/Last-Modified version check |
| Premium-rate rule | SA toll/premium ranges (087, 091, 092) — the genuinely local built-in | Static, from the ICASA numbering plan |
| Your block list | Whatever you add yourself | Instant, offline |

Point *Settings → Custom feed* at a South African community list when one
exists and it syncs like any first-class feed.

> For marketing calls, the NCC's National Opt-Out Registry (live since
> October 2026) is the consumer route — it stops registered numbers from
> dialling you, but it is an opt-out registry, not a spam-number list, so it
> complements rather than replaces this app.

## Privacy

- All data (block list, blocked-call log, feed cache, settings) lives in a
  local Room database. `allowBackup=false`.
- Network traffic is only outbound HTTPS/HTTP to the feed URLs.
- No account, no telemetry, no analytics, no ads.

## Building

```bash
# Prereqs: JDK 17, Android SDK (platform 35, build-tools 35), Gradle 8.14
echo "sdk.dir=/path/to/android-sdk" > local.properties
export JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

### Testing on the emulator

One-time setup (needs `/dev/kvm` for a usable boot; ~4 GB for the system image):

```bash
export JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk
export PATH=$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator
sdkmanager "emulator" "system-images;android-35;google_apis;x86_64"
avdmanager create avd -n PhoneShield -k "system-images;android-35;google_apis;x86_64" -d pixel_7
```

Then, per session:

```bash
emulator -avd PhoneShield -no-window -no-audio -no-boot-anim -memory 4096 &
adb wait-for-device && adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.sam.phoneshield android.permission.POST_NOTIFICATIONS
# Full role names are required; the short ROLE_* constant names fail:
adb shell cmd role add-role-holder android.app.role.CALL_SCREENING com.sam.phoneshield
adb shell cmd role add-role-holder android.app.role.CALL_REDIRECTION com.sam.phoneshield
adb shell am start -n com.sam.phoneshield/.ui.MainActivity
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

### Regenerating the bundled seed

`app/src/main/assets/spam_seed.json` is generated by
`scripts/make_seed.py`, which downloads the CallShield JSON (MIT license)
and compacts it into parallel `numbers`/`types`/`reports` arrays (~1.4 MB):

```bash
python3 scripts/make_seed.py            # re-download + regenerate
python3 scripts/make_seed.py dump.json  # regenerate from a local copy
```

## Attribution

- **CallShield** — community spam-number database, MIT license, by
  SysAdminDoc. Derived from public US FCC/FTC complaint data, PhoneBlock and
  community reports. https://github.com/SysAdminDoc/CallShield
- **ICASA** — South African numbering plan (2016 amendment) for the
  premium-rate NDC ranges (087, 091, 092).
- **NCC** — National Opt-Out Registry reference (consumer opt-out).

## Project layout

```
app/src/main/java/com/sam/phoneshield/
  PhoneShieldApp.kt          wiring, channels, first-run seed, meta helpers
  call/ScreenCallService.kt  CallScreeningService: reject or silence
  call/RedirectService.kt    CallRedirectionService: silent forward
  call/Notifier.kt           blocked-call notification + action receiver
  data/SpamStore.kt          in-memory verdict engine (the hot path)
  data/NumberNormalizer.kt   handle → candidate digit forms, emergency set
  data/PrefixRules.kt        SA premium-rate NDC rule
  data/SettingsRepo.kt       settings blob (Moshi) in the meta table
  data/SyncWorker.kt         WorkManager periodic + on-demand feed sync
  data/sources/SpamSource.kt CallShieldSource, UrlSource, SeedLoader, fetcher seam
  ui/…                       Compose/Material3 screens
app/src/test/java/…          JVM unit tests (normalizer, rules, store, sources)
scripts/make_seed.py         seed generator
```
