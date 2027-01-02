# Changelog

## 1.0.5 (versionCode 11) — New Identity + scraper quota rotation

Brandon, on device: "If scraper has a failure, get new
identity. Also new identity isn't working right". His log
proves 1.0.4 recovery + crawl advance worked (Tor ON in 5s,
4 videos saved in ~70s), then valid items returned no-media
and a login-wall download: a site free-view quota per
identity, consumed partly by manual views, so rotation
after 5 saves alone cannot reset it in time.

Proven New Identity defects:
- Tor state stayed On through NEWNYM, so manual/crawl callers
  continued instantly on the old circuits; the crawl's
  wait-for-ready was a no-op.
- Tor rate-limits NEWNYM (one honoured signal per 10s;
  extras deferred despite 250 OK — control-spec/Tor source
  MAX_SIGNEWNYM_RATE). We never spaced signals, so a second
  rotation inside the window silently did nothing yet.
- No circuit-established confirmation, no result surfaced;
  clear/tab-reset happened before NEWNYM with loads ungated
  in between.
- Storage clear was incomplete vs Tor Browser New Identity:
  ClearFlags.SITE_DATA excludes AUTH_SESSIONS, all sessions
  shared one private storage context (async teardown could
  resurrect quota cookies/storage into the fresh tab), and
  captured download Cookie headers survived rotation. For a
  site whose free-view quota is keyed on client state, that
  is exactly the state that must die. Now: close all tabs,
  bump storage-context generation (contextId per identity),
  clearData(ALL) + old session context, drop captured
  download headers, fresh tab in the new partition.
- Collect could target the about:blank tab after reset:
  "Missing host permission for the tab" page-snapshot errors
  repeated in the device log.
- Media sniff window was a fixed 8s regardless of config.

Fixes:
- Identity rotation serialized and gated: loads block,
  rate-limit wait shown in Tor status, cookies/storage/
  cache cleared + tabs reset, SIGNAL NEWNYM, clean circuits
  confirmed via circuit-established before On. Failure
  restarts Tor and waits; result + time in Diagnostics
  ("Last new identity"). NEWNYM only promises clean circuits
  for new streams; guard deliberately unchanged.
- Scraper failure = quota signal: no-media, login-wall/save
  failure, or collect failure rotates identity immediately
  and retries the same item (max 3 rotations/item, counts
  rolled back, never permanently failed/inaccessible).
  Listing failure rotates once then keeps bounded retries.
  Config toggle "New identity on failure (quota reset)",
  default on. Success rotation every N saves kept.
- Crawl UI/log: "Quota reached — rotating identity,
  retrying item" + rotation count; sniff duration/detected
  count logged per item; adaptive sniff wait up to the
  config timeout (15-45s), early-exit on detection.
- Extension collect never targets a non-injectable tab;
  exact-URL tab match first. Identical consecutive log
  lines deduped for 60s. Bridge extension 0.5.4.

Device-unproven until retest: exit actually changes and
quota resets after rotation; no-media item saves on retry.

## 1.0.4 (versionCode 10) — Tor keeps disconnecting (scraper crawl)

Brandon, on device: "Tor keeps disconnecting" / "I open the
scraper and it eventually fails cause tor disconnects".

Proven defects (code + tor-android 0.4.9.18.1 AAR inspection):
- tor-android's TorService is a plain background service (no
  foregroundServiceType, no startForeground in the AAR). Nothing
  held process importance, so Android Doze / Samsung battery
  management could kill Tor while backgrounded or mid-crawl.
- No auto-recovery existed: STATUS_OFF, binder death, NEWNYM
  failure, SOCKS-port race, and bootstrap stall all sat in
  Off/Error until manual restart. No health monitor after On,
  so silent Tor death left the UI claiming connected.
- Tor-paused downloads were PAUSED and nothing auto-resumed
  them when Tor returned; scraper awaitCompletion waited on
  that pause forever (crawl hung at "Saving").
- Listing-load failure during a Tor drop was terminal crawl
  ERROR; an item visited during a drop counted inaccessible.

Fixes:
- specialUse foreground keepalive service + notification while
  Tor is desired on (dataSync rejected: 6h/24h cap on
  Android 15+ would kill long crawls). Optional battery-
  exemption request in Settings diagnostics with explanation.
- Auto-recovery with capped backoff (2s..60s) on status OFF,
  binder death, error broadcast, health-probe failure
  (circuit-established, 10s interval, 3 strikes), bootstrap
  stall (90s no progress), port mismatch, NEWNYM failure
  (full restart, never silent old circuits). Config errors
  (invalid bridges) never auto-retry. Connectivity callback
  triggers immediate recovery when network returns.
- Downloads requeue (never Tor-PAUSED) and auto-resume the
  exact specified item when Tor returns; socket death while
  Tor is down requeues instead of terminal FAILED.
- Crawl: Tor loss = pause at gate with "Tor reconnecting —
  crawl paused, will resume automatically"; listing loads
  retry bounded (5), item Tor-loss counts roll back and the
  exact item retries; counts/rotation counter preserved.
- Tor transitions, bootstrap %, recovery attempts, network
  changes, and crawl Tor retries log redacted with timestamps
  ([tor] / [scraper] lines). Diagnostics: Tor reconnects,
  last Tor event, battery unrestricted.
- torrc circuit options explicit at Tor-manual defaults
  (LearnCircuitBuildTimeout 1, CircuitBuildTimeout 60,
  NewCircuitPeriod 30, MaxCircuitDirtiness 600 unchanged —
  raising it would link more crawl activity per circuit,
  MaxClientCircuitsPending 32).

- Stuck after first video: Tor-paused download + crawl
  awaitCompletion infinite wait (above), plus no awaiting-reason
  or watchdog. Now: awaitCompletion auto-resumes paused items
  when Tor is ready and logs 180s stalls; crawl UI shows
  "Waiting on" (download/Tor/next item/rotation); 120s crawl
  watchdog logs phase/page/item/awaiting, surfaces it, and
  attempts recovery. Fixture tests prove 3-item sequential
  advance and rotation exactly at 5 successes.

Device-unproven until Brandon's retest: whether Samsung kills
the process despite the foreground service, reconnect count
during a real crawl, and the exact original disconnect cause
(the new [tor] log lines will prove the sequence if it recurs).

## 1.0.3 (versionCode 9) — only download what was specified

Brandon, on device: "The video download doesn't start
properly" / "It should only download what was specified."
Audit-proven mechanisms that could fetch or start something
other than the exact specified item, all fixed:

- A fresh manual tap (and the new Start now button) runs
  exactly that item next, pausing a different active download;
  it no longer waits behind earlier queued work. Re-tapping an
  identical queued/paused/active URL starts that record
  instead of duplicating it.
- Queued records from a previous session no longer auto-start
  on launch; they wait as Paused until Resume/Start now.
- A user-picked HLS quality is exact: if the re-fetched master
  no longer lists it, the download fails with a named message
  instead of silently substituting another variant.
- Media attribution no longer falls back to the active tab:
  unattributable detections are dropped, so another page's
  media cannot appear in this page's list.
- Scraper: selector configs download only selector matches
  (no sniffed-HLS substitution); video configs never
  substitute image/audio/subtitle for the specified video;
  sniffed media must belong to the item page.
- Downloads now send the page Referer/Origin and, for the
  captured host only, the Cookie header the player's own
  request carried (bridge extension 0.5.3 captures it;
  in-memory only, never persisted or logged). HTTP 403/404/
  410/429 failures explain themselves in the UI.
- Queue honesty: queue position / waiting-behind labels,
  connecting and waiting-for-first-byte states, stall
  detection after 45s without data, error text for every
  non-complete state.
- Worker loop and enqueue paths can no longer die silently:
  exceptions are logged (redacted) and the worker retries;
  Tor-pause, enqueue, variant-picker, and HTTP failures log.

Still device-unproven until Brandon's retest: cookie capture
visibility in GeckoView webRequest, CDN acceptance of the
re-fetch with page session headers, start-now behavior with a
real stuck queue.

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
