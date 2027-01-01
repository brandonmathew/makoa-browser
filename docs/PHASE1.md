# Phase 1 — core browser

Date: 2027-01-01. Scope: tabs, bookmarks, Tor UX, bridges,
security levels, hardening, screenshot-QA CI fix. CI outcome is
recorded at the bottom.
**CI green proves compile/tests/screenshots only** — Tor routing,
Gecko behavior, IPtProxy transports, and every pref taking effect
remain device-unproven until an S25 run. Brandon receives one
finished v1 APK, not incremental builds.

## What was built

- **Tabs:** multiple private-mode GeckoSessions, tab tray
  (open/close/switch, titles, current-tab highlight), per-tab
  address/search bar, back/forward/reload/stop, find-in-page
  (SessionFinder, match count), desktop-site toggle (UA +
  viewport mode, reload), share/copy URL, window-open creates a
  new tab. No history anywhere: private sessions, no history
  table, tab state is memory-only.
- **Bookmarks:** Room 2.8.5 (KSP compiler), add/list/open/delete,
  star toggle in the address bar, empty state. The database has
  exactly one table (`bookmarks`).
- **Tor UX:** connecting/bootstrap %, connected, error with retry,
  restart Tor, New Identity with confirmation (clear cookies/
  storage/cache/permissions via StorageController + purge history
  + reset all tabs, then NEWNYM). Fail-closed preserved: no loads
  before Tor On + proxy prefs verified, `about:` exempt only.
- **Bridges:** IPtProxy 5.11.0 Controller API verified from the
  AAR with javap (`Controller(stateDir, enableLogging,
  unsafeLogging, logLevel, OnTransportEvents)`, `start(name, "")`,
  `port(name)`, `stop(name)`; constants obfs4/snowflake/webtunnel/
  meek_lite/dnstt). Settings UI: enable switch (default off),
  transport selection (Auto/plain/obfs4/Snowflake/WebTunnel/
  meek_lite/DNSTT), paste bridge lines with live parse validation
  (injection-safe parser, errors by line number, line content
  never logged), save + restart Tor. Transports start before
  torrc is written; allocated loopback ports become
  `ClientTransportPlugin <name> socks5 127.0.0.1:<port>` lines.
  Misconfiguration is a Tor Error state — never a silent fallback.
  One Controller instance per process; IPtProxy logging disabled
  so bridge addresses are not written to disk. Legacy transports
  (obfs2/obfs3/scramblesuit) parse but are rejected at start with
  an honest error (IPtProxy cannot start them).
- **Security levels:** Standard/Safer/Safest settings UI with
  explanations. Enforcement layers: level prefs re-asserted via
  GeckoPreferenceController (autoplay, downloadable fonts,
  MathML, SVG, WebGL), per-session `allowJavascript` for direct
  loads (Safest: off everywhere; Safer: off for HTTP clearnet),
  built-in extension `webRequestBlocking` script-request policy
  (Safer/Safest) + media tap-to-play in the content script.
  Known gap: inline scripts on an HTTP page reached by link
  click at Safer cannot be blocked by request filtering, and
  GeckoView has no NoScript per-site JS API — see
  docs/HARDENING.md.
- **Hardening:** expanded pref set (first-party isolation, total
  cookie protection cookieBehavior=5, ETP strict via
  ContentBlocking settings, standardized Android-10 UA, RFP +
  letterboxing, WebRTC/media-devices/sensors/geo/notifications/
  push/service-workers/DRM off, permission delegate denies all
  content/media/Android permission requests, telemetry/captive-
  portal/Safe-Browsing off, referrer trimming, punycode, query
  stripping, clear-on-shutdown). Proxy prefs read-back verified,
  fail closed on mismatch. Parity checklist: docs/HARDENING.md.
- **Media badge:** detected-media count per tab; tap opens the
  detected list (kind + URL). Downloading is Phase 2, labeled as
  such in the dialog.
- **Screenshot QA:** every new screen/state captured at the S25
  profile (1080×2340, 360×780dp @3x), light + dark, fontScale
  1.0 and 1.3 variants: shell (starting/on/error, Safer pill,
  find bar, media dialog, new-identity dialog), tab tray,
  bookmarks (list/empty), settings (standard/bridges/bridge
  error), crash screen. CI now verifies goldens **before**
  recording, publishes screenshots to `screenshots-review` on
  success **and** failure, and re-fails the job at a final gate
  if verification failed.
- **Tests:** tab state transitions, security-level JS policy,
  bookmark repository logic, bridge line parsing/validation
  (28 tests), torrc generation incl. plugin lines, Gecko prefs
  per level. Pure-logic subset also compiled/run standalone in
  the authoring VM (56 tests) since Gradle cannot run there.

## Proven vs unproven

**Proven by CI (final run below):** compiles with Room/KSP,
lint, unit tests, screenshot record/verify, debug APK assembly.

**Unproven until device:** everything behavioral — Tor bootstrap
with/without bridges, IPtProxy transport start + port allocation,
Gecko actually proxying, prefs existing/taking effect in 162,
extension script blocking, tab session
lifecycle, Room on-device, S25 density confirmation.

## Blockers / open decisions (unchanged)

- Stable signing keystore (GitHub secret + owner backup) — still
  pending; debug signing only, no secrets in repo.
- Final app icon — placeholder.
- tor-android GitLab migration / 0.4.9.18.2 publication — re-check.
- IPtProxy GPL-3.0 (Lyrebird) identification is in
  THIRD_PARTY_NOTICES.md; full license texts + corresponding
  source obligations must close before release beyond the owner.
- targetSdk 36 → 37 move still deliberate/separate.

## Next step

Phase 2 (media): sniffer refinement (per-tab attribution token,
MSE/blob), badge list with quality/variants, download manager
over Tor SOCKS (direct resumable + HLS playlist/segment/remux),
SAF save folder, progress/pause/resume, partial-file handling.

## CI outcome

**Green:** run 53172582953
(https://github.com/brandonmathew/makoa-browser/actions/runs/53172582953),
commit `9b8b440` — lint, screenshot verify against committed
goldens (before record), unit tests + screenshot record, debug
APK build all success. 24 reviewed S25-profile goldens committed
under `app/screenshots/` (light/dark, fontScale 1.0/1.3).

Failures fixed on the way: missing `dp` import in SettingsScreen
(compile), find-in-page flag literals replaced with the verified
`GeckoSession.FINDER_FIND_*` constants (lint WrongConstant; also
corrected the values — forward=0, backwards=1), media dialog
compacted, settings captures scrolled so bridge/error/diagnostics
states are actually visible. Intermediate runs failed only at the
new final gate while goldens were being reviewed — by design.
