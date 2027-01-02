# Changelog

## 1.0.2 (versionCode 8) — content-script native messaging fix

Root cause proven by Brandon's S25 diagnostics on 1.0.1
(Tor 100%, native port connected, media detections 15,
content-script pages 0, snapshot timeout, one native-port
disconnect) plus Mozilla's GeckoView documentation: native
messages from a **content script** are dispatched to the
session-level delegate
(`session.webExtensionController.setMessageDelegate`), while
the extension-level delegate
(`extension.setMessageDelegate`) receives only background
messages. Makoa registered only the extension-level delegate,
so `content-ready` and `page-snapshot` replies from
`content.js` were lost — collect timed out with no error —
while background native messaging (webRequest media fallback)
worked. See docs/PHASE6.md for sources.

- Register the session-level message delegate for every
  session (existing and future).
- Page collection primary path is now a self-contained
  `tabs.executeScript` collector returning the snapshot to
  the background, which replies over proven background native
  messaging; declarative content script is the fallback.
  Every await is timeout-bounded; collect always replies
  snapshot or error, never silence.
- Native port reconnects with backoff after disconnect;
  heartbeat + diagnostics (last collect path, last bridge
  message, last content-ready).
- Manifest declares `"incognito": "spanning"` explicitly.
  Bridge extension 0.5.2.

## 1.0.1 (versionCode 7) — extension tab/content-script fix

Root cause proven by Brandon's S25 diagnostics on 1.0.0
(2027-01-01): Tor 100%, proxy prefs verified, bridge extension
installed, but content-script pages 0 and last error
"Script injection proof failed: no-active-tab". Auto-detect
and media detection therefore never worked on device.

- `webExtensionController.setTabActive(session, active)` now
  called on tab select/open/close/reset (API verified in
  GeckoView 162 sources). v1.0.0 never called it, so the
  bridge background saw no active tab.
- Private-browsing allowance is awaited before the extension
  is declared ready; page loads queue behind extension
  readiness (20s deadlock guard) so no page loads without a
  content script. Allowance/install failures surface in
  diagnostics + the redacted log.
- Background tab lookup falls back to all-tabs + native-known
  active URL; collect-page re-injects `content.js` once when
  a page predates the extension. Bridge extension 0.5.1
  (version bump so `ensureBuiltIn` reinstalls it).
- Snapshot errors propagate to the dialog, diagnostics
  (native port, media detections, last snapshot/extension
  error rows), and the redacted log — no longer discarded.
  Auto-detect reloads-and-retries once on retryable errors
  and when the page was loaded with JS off; the failure
  dialog states the actual error instead of assuming no
  listing page was loaded.
- webRequest listener registration guarded so a throw cannot
  kill background evaluation before `connectNative`.

## 1.0.0 (versionCode 6) — Phase 5 polish/QA/release prep

- Diagnostics completed: component versions, Tor bootstrap,
  bridges state, storage counts, last crash, log location/size,
  copy/share/clear redacted logs, About/updates (no silent
  engine updates, no in-app update check).
- Screenshot matrix sweep: browser menu, loading, page error,
  find-no-matches, media-empty, Safest settings, diagnostics
  dark/font-1.3, About, crawl stopped, dry-run loading, scraper
  error, delete/discard dialogs, bookmarks empty font-1.3
  added; every golden visually inspected.
- Accessibility: light secondary darkened to 4.7:1 contrast;
  Tor status dot colors theme-aware (≥3:1 on dark surfaces);
  full color scheme (no baseline lavender), outline/editor
  contrast fixes, semantics pass (roles, labels, headings,
  live regions), media badge no longer error-red or clipped,
  HTTP warning icon instead of padlock. 92 screenshot goldens.
- Leak/fail-closed audit (docs/LEAK_AUDIT.md) with fixes:
  proxy-pref verification fail-closed while pending + full
  critical-key readback; http/https-only navigation (no
  external-app handoff); SOCKS port pin enforced; new-identity
  failure blocks browsing; redirect credential-header
  stripping; redactor coverage (bare hosts, IPs, credentials,
  bridge lines); crash-file pruning; clear-on-exit; `:crash`
  process no longer builds engines; Tor restart/stop races
  closed; bootstrap polling stops on error.
- Docs: README final, LEAK_AUDIT, ACCEPTANCE (S25 checklist),
  RELEASE (signing/icon decisions + update procedure),
  THIRD_PARTY_NOTICES (DNSTT CC0 verified from primary source).
- CI reports APK size + SHA-256 per build.
- Still open: stable signing keystore + final icon (Brandon's
  decisions); device behavior unproven until S25 acceptance.

## 0.5.0-phase4 (versionCode 5) — userscripts

Tampermonkey metadata/match patterns, GM APIs with
authenticated per-script boundary and permission prompts,
manager + code editor, SAF import, Tor-only URL install/update
with review, hash-pinned @require. 67 screenshot goldens.

## 0.4.0-phase3 (versionCode 4) — scraper

Saved site configs, auto-detect, dry run, JSON import/export,
sequential visible-tab crawl, inaccessible skipping, identity
rotation every 5 successes, persisted resume. 51 goldens.

## 0.3.0-phase2 (versionCode 3) — media

Per-tab media sniffer + badge list, Tor-only download manager
(direct resumable + HLS/AES/remux), SAF save folder, DASH
detect-only honestly labeled. 35 goldens.

## Phase 1 — core browser

Tabs, Room bookmarks, Tor UX/new identity, IPtProxy bridges
(default off), Standard/Safer/Safest, hardening parity doc.
24 goldens.

## Phase 0 — spike

GeckoView 162 + tor-android scaffold, crash handling with
redacted external-files logs, media-sniff extension proof,
Roborazzi S25 screenshot QA, CI. 9 goldens.
