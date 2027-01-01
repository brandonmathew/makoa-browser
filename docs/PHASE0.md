# Phase 0 — spike findings, pinned versions, open risks

Date: 2027-01-01. Scope: prove the risky APIs/dependencies with a
minimal but real scaffold. **CI is green** (see CI outcome below):
the scaffold compiles, lints, unit tests pass, screenshots record
and verify against committed goldens, and a debug APK builds.
That proves compile/test only — the first device run is still the
real behavior test. This document separates what was verified
from primary sources, what is wired but unproven, and what is
deliberately deferred.

## Pinned versions (verified 2027-01-01)

All versions were checked against primary Maven metadata, POMs, or
AAR contents — not search-result snippets.

| Component | Pinned | Source / notes |
|---|---|---|
| Gradle wrapper | 9.6.0 | services.gradle.org said current = 9.9.4; 9.6.0 chosen because it is AGP 9.5's minimum/default and safer with Kotlin 2.4.21 than jumping to 9.9.4 |
| Android Gradle Plugin | 9.5.3 | Latest stable in Google Maven metadata (9.6/9.7 were RC/alpha). Requires Gradle 9.6.0+, JDK 17, build-tools 36.0.0, supports compileSdk ≤ 37 |
| Kotlin + Compose compiler | 2.4.21 | Latest stable Kotlin was 2.5.0, but AGP 9.5 built-in-Kotlin examples and GeckoView 162's POM (kotlin-stdlib 2.4.21) align on 2.4.21. Compose compiler version must equal Kotlin. **AGP 9 has built-in Kotlin: do not apply `org.jetbrains.kotlin.android`** |
| Compose BOM | 2026.12.00 | Latest stable in Google Maven; Compose 1.12+ requires compileSdk 37 + AGP 9 |
| activity-compose / core-ktx / lifecycle-runtime-ktx | 1.13.1 / 1.20.0 / 2.11.1 | Latest stable in Google Maven |
| kotlinx-coroutines-android | 1.11.0 | Latest stable on Maven Central |
| GeckoView arm64 (`org.mozilla.geckoview:geckoview-arm64-v8a`) | 162.0.20261218144139 | Mozilla Maven (`https://maven.mozilla.org/maven2/`) latest/release. AAR verified: minCompileSdk 37, manifest minSdk 26, MPL-2.0 |
| tor-android (`info.guardianproject:tor-android`) | 0.4.9.18.1 | Maven Central latest. **Discrepancy:** the Guardian Project README advertises 0.4.9.18.2, but that version 404s on Maven Central and Guardian's own gpmaven only lists 0.4.8.16 — so 0.4.9.18.1 is pinned. README also says the project is moving to Tor Project GitLab and the GitHub repo will be sunset; migration instructions were not yet released when checked. Re-check coordinates before Phase 1 |
| IPtProxy (`com.netzarchitekten:IPtProxy`) | 5.11.0 | Maven Central latest. Licenses per POM: MIT, GPL-3.0, BSD-3-Clause. Provides Lyrebird/obfs4, Snowflake, DNSTT transports |
| JUnit / Robolectric / Roborazzi | 4.13.2 / 4.18.1 / 1.85.0 | Latest stable; Roborazzi chosen over Paparazzi (2.0.0-alpha06, still alpha) |
| GitHub Actions | checkout v7.0.1, setup-java v6.3.0, setup-android v4.0.4, upload-artifact v7.0.2 | Latest releases via GitHub API |

### Forced choices

- **compileSdk 37.2** is forced: GeckoView 162 and tor-android
  0.4.9.18.1 declare `minCompileSdk=37`, and tor-android also
  declares `minCompileMinorSdk=2` (found by CI AAR-metadata
  check). CI installs `platforms;android-37.2`.
  **targetSdk stays 36** for Phase 0 — opting into Android 17
  target behavior is a separate, deliberate step.
- **minSdk 26** is GeckoView's floor. **arm64-v8a only** (target
  device); other ABIs are a later explicit decision.
- `useLegacyPackaging = true` for jniLibs: tor-android/IPtProxy
  ship native executables as `.so` files that must be extracted.

## API findings (verified from AAR bytecode / official docs)

### tor-android 0.4.9.18.1

Inspected `classes.jar` with `javap`:

- `org.torproject.jni.TorService` starts Tor automatically in
  `onCreate`; `ACTION_START` is not the sole trigger. Status is
  broadcast (`ACTION_STATUS` / `EXTRA_STATUS`: OFF, STARTING, ON,
  STOPPING) via LocalBroadcastManager; ON fires when the control
  event reports `CIRCUIT_ESTABLISHED`.
- Bootstrap percent is **not** broadcast — poll
  `getInfo("status/bootstrap-phase")` on the bound service and
  parse `PROGRESS=` / `SUMMARY="..."` (implemented in
  `BootstrapParser`, unit-tested).
- The library writes a defaults-torrc with auto ports; the user
  torrc from `TorService.getTorrc(context)` overrides it, which is
  how Makoa pins loopback SOCKS `127.0.0.1:9150` with a
  `SocksPolicy` (implemented in `TorConfig`, unit-tested).
- `TorControlConnection.signal("NEWNYM")` is the new-identity
  primitive. It does **not** clear cookies/storage/tabs — the app
  must coordinate that (Phase 1+; scraper identity rotation depends
  on it).
- jtorctl is no longer a separate dependency; control classes are
  inside the AAR. GeoIP data ships as raw resources.

### GeckoView 162

- **No public proxy API.** Proxy/hardening goes through prefs.
  Two mechanisms are combined, because neither alone is a fully
  documented production contract:
  1. A config YAML (`prefs:` map) written before runtime creation
     and passed via `GeckoRuntimeSettings.Builder.configFilePath`.
     The format is documented by Mozilla, but it originated as a
     debug/automation config.
  2. Re-asserting the critical proxy prefs through
     `GeckoPreferenceController` — which exists in 162 but is
     annotated `@ExperimentalGeckoViewApi` — then **reading them
     back** and failing closed (blocking loads) if they do not
     match. The shell diagnostics card shows this verification
     state honestly.
- Prefs set (each still needs on-device confirmation that it
  exists and takes effect in 162): SOCKS5 `127.0.0.1:9150` with
  remote DNS, empty `no_proxies_on`, DoH off (`network.trr.mode=5`),
  DNS prefetch/predictor/speculative-connect off,
  `privacy.resistFingerprinting` + letterboxing, tracking/
  fingerprinting/cryptomining protection, WebRTC off, geo/battery
  off, Safe Browsing lookups off (they leak), HTTPS-only with
  onion allowlisting, `en-US, en` accept languages.
- Private-mode `GeckoSession` (`usePrivateMode(true)`) = no
  history, isolated storage. Navigation delegate denies every
  top-level load until Tor is ready (fail closed, `about:` exempt).
- Built-in WebExtension: `ensureBuiltIn("resource://android/assets/extensions/makoa-bridge/", "makoa-bridge@makoa.browser")`,
  `setAllowedInPrivateBrowsing(true)`, native messaging app name
  `makoa`. Required permissions include `geckoViewAddons` and
  `nativeMessagingFromContent`. The bridge observes
  `webRequest.onHeadersReceived` for media (never blocks/modifies),
  reports content-script readiness, and proves dynamic injection
  via `tabs.executeScript` on native command — the userscript
  foundation. All of this is wired but **unproven until device
  run**.

### IPtProxy 5.11.0

Dependency pinned and bridge torrc shape recorded
(`TorConfig.BridgeSettings`), but transports are **not started**
in Phase 0: the exact `IPtProxy.Controller` API was not verified
from the AAR, and fake wiring would be worse than none. Bridges
remain an option, default off, wired in Phase 1 after API
verification.

### Screenshot QA profile (Galaxy S25)

Physical panel 1080×2340 (~416 ppi). A measured S25 capture
reported Android density **480 dpi (xxhdpi, 3×)**, logical size
**360×780 dp**, default font scale 1.0 — that measured profile is
what `ScreenshotTest` encodes (`w360dp-h780dp-xxhdpi`, density
3.0), light + dark, fontScale 1.0 and 1.3. An assumed 450 dpi
profile exists in some device databases; it was rejected in favor
of the measured one, but the density still needs confirmation on
Brandon's actual device (diagnostics should display it).

Goldens **cannot be generated in the authoring VM** (Gradle daemon
broken there). CI runs `recordRoborazziDebug` and uploads the
screenshots as an artifact for visual review; only after review
are goldens committed under `app/screenshots/`, at which point CI
also runs `verifyRoborazziDebug`. Unreviewed goldens are never
rubber-stamped.

## CI outcome (2027-01-01)

Green runs: 53162506752 (first green, commit 44bdd8b),
53165814167, 53166401910, and 53167056805 (commit 76b6e77,
screenshots reviewed from this run). Workflow: lint, unit tests +
`recordRoborazziDebug`, `verifyRoborazziDebug` once goldens
exist, debug APK (arm64-v8a, debug signing only), artifact
uploads, and publishing recorded screenshots to the throwaway
`screenshots-review` branch (artifact download requires auth,
which blocked visual QA from the authoring VM; the branch is
fetchable over git). Record step uses `--no-build-cache` —
a cached record task produced no screenshot files.

Failures fixed on the way (each a root-cause fix, nothing
disabled): SDK package name `platforms;android-37.0`/`.2`
(plain `android-37` does not exist); compileSdk 37.2 for
tor-android `minCompileMinorSdk`; lint `UnsafeOptInUsageError`
false positive on the experimental Gecko pref API (Kotlin
`@OptIn` present; targeted `@SuppressLint` with comment);
Maven Central HTTP 429s in CI (Google Maven Central mirror
preferred in `settings.gradle.kts`); screenshot-test helper
missing `@Composable`; redactor onion/token regexes and a YAML
header assertion; Robolectric SDK 36 sandbox needs JDK 21 in CI
(app still compiles to Java 17); Compose test rule needs
`ui-test-manifest` (debug) for `ComponentActivity`. CI surfaces
Gradle/lint/JUnit error lines as annotations
(`.github/scripts/run-gradle.py`) because unauthenticated job
logs return 403.

Screenshot QA: all 9 screenshots (shell Tor
starting/connected/error + crash screen; light/dark; fontScale
1.0/1.3; 1080×2340) were visually inspected. Fixes from review:
address placeholder shortened to one line ("Search or enter
address" — DuckDuckGo remains the search engine; the long
placeholder wrapped and inflated the field), crash-screen
buttons never wrap, and Restart is full-width below Copy/Share
(it clipped at fontScale 1.3). Reviewed goldens are committed
under `app/screenshots/`; CI verifies against them.


## What is proven vs unproven

**Verified locally (no Gradle):** file structure; XML/JSON
validity; JS syntax; dependency coordinates exist in their Maven
repos; AAR metadata (minCompileSdk/minSdk/licenses/native libs);
tor-android and GeckoView API surfaces via bytecode inspection;
pure-logic unit tests written for redaction, media classification,
address resolution, torrc generation, bootstrap parsing, and
Gecko prefs (written, not yet run).

**Proven by CI:** it compiles (AGP 9 built-in Kotlin, Compose
BOM 2026.12, experimental Gecko pref API), lint passes, unit
tests pass, screenshot tests record/verify at the S25 profile,
and the debug APK assembles.

**Unproven until device:** Tor bootstrap + SOCKS pinning against
the library defaults; Gecko actually using the proxy prefs (and
letterboxing/RFP behavior); extension install in private mode,
webRequest media events, native messaging round-trip, script
injection proof; crash handler + `:crash` process behavior;
S25 density confirmation; APK size/installability.

## Open decisions / risks

- **Stable signing keystore** (GitHub secret + owner backup) —
  still pending. Phase 0 is debug-signed only; no keystore or
  secret is in this repo. Until this is settled, every CI APK is
  effectively a different app signature.
- **Final app icon** — current adaptive icon is a placeholder.
- **tor-android migration** to Tor Project GitLab may change
  coordinates; re-check before Phase 1 and watch for 0.4.9.18.2
  actually publishing.
- **IPtProxy GPL-3.0 component** identification + source
  obligations (see THIRD_PARTY_NOTICES.md gaps).
- **targetSdk 36 → 37** move, including Android 17
  `ACCESS_LOCAL_NETWORK` implications for loopback SOCKS/control
  (deliberately not requested in Phase 0).
- Custom-browser fingerprintability is accepted per the plan
  (scripts win over uniformity), but the pref set above is the
  uniformity floor — do not weaken it casually.

## Next step

First device run on the S25 against the diagnostics card: Tor
bootstrap %, proxy-prefs verified = yes, bridge installed,
content-script proof counting, script injection proof received,
media badge counting on a media page, crash handler behavior,
and confirming the actual display density. Only then start
Phase 1. (Brandon receives one finished v1 APK, not incremental
test builds — device proof is internal validation, not a
delivery.)
