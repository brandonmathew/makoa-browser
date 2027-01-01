# Makoa Browser — Spec & Build Plan

Date: 2027-01-01
Status: Awaiting Brandon's approval to build. No repo created yet, no code written yet.
Owner/use: Brandon only, sideload APK on Galaxy S25 (SM-S931U). Source in a new **public** GitHub repo; personal site configs/scripts never go in the repo.

## 1. What we're building

A Tor browser for Android with first-class user scripts, built-in media detection/downloading, and a built-in site scraper driven by saved site configs.

Core decisions from the Q&A (2027-01-01):

| Area | Decision |
|---|---|
| Engine | Custom **GeckoView** app (not WebView, not a Tor Browser fork). Control/features first. |
| Anonymity goal | Serious: no fingerprinting/tracking as far as a custom browser can achieve. Hardened as close to Tor Browser as GeckoView allows. |
| Scripts vs anonymity | **Scripts win.** Full-power userscripts even though they can fingerprint. Everything else stays as uniform as possible. |
| Tor | **Built-in**, no Orbot. Bridges/pluggable transports as an option, default off. |
| Security levels | Tor-style **Standard / Safer / Safest**. Scraper/scripts force Standard (JS on) for their sites. |
| History | **No history.** Bookmarks allowed. Scripts/site configs persist. |
| Search | DuckDuckGo, no search suggestions/autocomplete (keystroke leak). |
| Userscripts | Tampermonkey-style JS. Create/edit in in-app editor, import `.user.js` files, install from URL. |
| Media detection | Built-in sniffer, separate from scraper. **Badge icon** with count; tap for detected-media list and downloads. No popups. |
| Scraper | **Built into the browser**, not a script. Saved site configs, reusable across sites with different URL structures. |
| Config creation | v1: auto-detect + manual pattern/selector tweak, dry-run preview, import/export JSON. Visual tap-to-teach picker is v2. |
| Crawl mode | Script/config chooses background fetch vs visible tab per crawl; Brandon's example uses a **real visible tab, one item at a time, sequential**. No background/screen-off running. Screen kept awake during a crawl. |
| Crawl control | User sets start page. Runs **until manually stopped**. Pause/stop with progress; resume state persisted. |
| Identity rotation | **New Tor identity after every 5 successfully saved videos.** Inaccessible items don't count. |
| Naming/dedupe | Files named by item ID, e.g. `382985.mp4`. Skip complete files, retry partials. Download to temp name, rename only when verified complete. |
| Login | Example site needs no login. No persistent session assumed; cookies/storage cleared aggressively. |
| Crash handling | Built-in handler, crash screen, logs to external files dir, **redacted** (no URLs/onion addresses/script contents/site configs). |
| UI quality | Professional, clean, one design system. **Screenshot QA of every screen/state** at S25 resolution/density/dimensions, light + dark. |
| Theme | Follow system. |
| Build | GitHub Actions CI builds the APK. **One finished APK with everything** — no incremental test APKs delivered. Internal CI builds/tests still happen per layer. |

### Honest anonymity caveat (accepted)

A custom browser cannot blend into the Tor Browser crowd. Makoa will copy Tor Browser hardening as closely as GeckoView permits, but a unique browser + custom scripts/scraper behavior is inherently more fingerprintable than stock Tor Browser. Brandon accepted this tradeoff for control/features.

## 2. Example scraper flow (the design target)

1. Listing pages by path pagination: `example.onion/page/{page}`, start page set by user.
2. Each listing page has several item links matching a pattern like `/video/{id}` (numeric ID). Nav/footer/other links ignored.
3. Sequentially, in a single visible tab, open each item link.
4. **Accessible:** URL routes to the proper `/video/382985` path → sniff/detect media → verify it returns 200 → save to the configured directory as `382985.mp4` → success count +1.
5. **Inaccessible:** URL stays where it already was → after the config's timeout, skip it. Does not count toward identity rotation.
6. After **5 successes**: new Tor identity (clear cookies/storage/tab state), then resume from the next link/page. Crawl state lives outside the page so it survives identity changes and app restarts.
7. Next listing page (`/page/3`, …) until Brandon stops it manually.
8. Already-saved complete IDs are skipped; partial files are retried.

The same engine must handle sites that *don't* look like `/page/2` + `/video/382985`: different pagination (query param, next-link, ID range, URL list), different item-link patterns/selectors, images as well as video, direct files as well as HLS.

## 3. Architecture

- **Language/UI:** Kotlin + Jetpack Compose, single-activity, Material 3 design system with Makoa tokens (color, type, spacing, shape, iconography). Follow-system light/dark.
- **Engine:** GeckoView (Mozilla Maven, stable channel, version pinned and verified at build start) + Mozilla Android Components only where they clearly help; avoid pulling in the whole Fenix stack.
- **Built-in WebExtension(s):** the bridge for everything GeckoView has no public API for:
  - Userscript injection (content scripts, run-at timing, match patterns)
  - Media sniffing (`webRequest` observation + DOM/media hooks, incl. MSE/blob streams)
  - Security-level script policy (NoScript-style enforcement)
  - Native messaging back to Kotlin (detected media, script GM API calls, scraper page data)
- **Tor:** classic Tor daemon embedded via tor-android (Guardian Project, moving to Tor Project GitLab — verify current artifact/repo at build start), `TorService`, SOCKS5 on loopback, control port for bootstrap status + `SIGNAL NEWNYM`. IPtProxy for obfs4/Snowflake/meek/webtunnel when bridges are enabled.
  - Arti (Rust) is the future client and supports onion clients/bridges, but classic Tor is the proven embeddable route with control-port identity rotation today. Revisit only if tor-android availability breaks.
- **Proxying Gecko:** GeckoView has no public proxy API; proxy + hardening prefs go through GeckoRuntime config/prefs at engine start (`network.proxy.socks`, `socks_port`, `socks_remote_dns`, no proxy bypass, DNS-over-HTTPS off, `.onion` as secure context, no HTTPS-only upgrade for onions). Verify exact mechanism against the pinned GeckoView version in Phase 0.
- **Downloads/media:** native download manager, all traffic through Tor SOCKS (never direct). HLS: parse master/media playlists, variant selection, segment download with retry/resume, AES-128 segment decryption if present, remux to MP4 (Media3 Transformer / MediaExtractor+MediaMuxer route; FFmpegKit is retired — do not depend on it). Direct files: resumable range downloads. Images: direct save with content-type/200 verification.
- **Storage:** Room/SQLite for bookmarks, scripts, site configs, crawl state, download records, detected-media session data. No history table. Save folder via Storage Access Framework (user picks folder once, persisted grant).
- **Crash/logging:** uncaught-exception handler installed first thing; separate-process crash activity (Copy/Share/Restart); `Android/data/<package>/files/crashlog.txt` + timestamped per-crash files; Tor/Gecko/scraper/script errors into the same system; redaction layer strips URLs, onion addresses, script source, and config contents; log rotation/size cap.

### Fail-closed rule

No page, script request, media download, or update check may ever go out direct. If Tor is not bootstrapped or dies, browsing/downloads block with a clear status screen — they never fall back to clearnet. This is tested, not assumed.

## 4. Feature spec

### 4.1 Browser core
- Tabs (open/close/switch, tab tray), address/search bar (DuckDuckGo, no suggestions), back/forward/reload/stop, find in page, desktop-site toggle, share/copy URL, bookmarks (add/list/open/delete), downloads list.
- Tor status UI: connecting/bootstrap %, connected, circuit/new-identity action, bridges settings (paste bridge lines, transport selection, default off).
- New Identity: NEWNYM + clear cookies/site storage/cache + close/reset tabs, with confirmation.
- No history, no autocomplete from history, private-by-default session behavior; clear-on-exit for site data.

### 4.2 Hardening (Tor Browser parity effort)
- `privacy.resistFingerprinting` + letterboxing, standardized user agent, font/language restriction, canvas/WebGL protections, first-party isolation / total cookie protection, WebRTC disabled or proxied-only (no IP leak), geolocation/sensors/camera/mic denied by default with per-site prompts only where sensible, tracking protection, HTTPS-only for clearnet (not forced on `.onion`), remote DNS through Tor, DoH off.
- Security levels:
  - **Standard:** all features enabled.
  - **Safer:** JS disabled on non-HTTPS, some fonts/math symbols disabled, HTML5 media tap-to-play.
  - **Safest:** JS disabled everywhere, stricter fonts/icons/images, media tap-to-play.
  - Scraper runs and userscript-matched sites explicitly require Standard for those sites; UI must make that visible, never silently downgrade the global level.
- A written parity checklist in the repo: each Tor Browser protection marked implemented / approximated / impossible in GeckoView, so claims stay honest.

### 4.3 Userscripts
- Tampermonkey-style metadata (`@name`, `@match`/`@include`, `@run-at`, `@grant`, `@require` handling decided in Phase 0 spike) and GM APIs: `GM_setValue/getValue/deleteValue/listValues`, `GM_xmlhttpRequest` (through Tor, cross-origin per grant), `GM_download` (to configured folder), `GM_openInTab`, `GM_addStyle`, `GM_notification`, `GM_setClipboard`, `unsafeWindow` semantics documented.
- Manager UI: list, enable/disable per script, per-script settings, console/log view (redacted in file logs), error surfacing.
- Create/edit in a real in-app code editor (syntax highlighting, line numbers, find/replace, unsaved-changes guard), import `.user.js`, install from URL (fetched over Tor, show source + permissions before installing, pin hash, update check optional/manual).
- Native-power APIs beyond Tampermonkey (save to folder, new identity, media list access) are permission-gated per script with explicit prompts.

### 4.4 Media detection & downloading (standalone)
- Sniffer observes network requests + page media elements + MSE; detects direct video/audio/image files, HLS (`.m3u8`), DASH (`.mpd`) where feasible, subtitle tracks where exposed.
- Badge with detected count on the toolbar; tap opens list: type, quality/variants, size if known, source page title; actions: download, copy URL, open.
- Download manager: progress, pause/resume/cancel, retry, speed/ETA, completed list, open file, reveal folder. All downloads through Tor, temp-file + verified rename, partial retry.
- HLS quality: manual downloads let Brandon pick variant in the list; scraper configs carry a quality rule (open decision: default proposal = highest available, configurable per config).

### 4.5 Scraper
- **Site configs** (saved, named, import/export JSON): listing URL template or next-link rule, start page/value, item-link pattern (regex/URL template) and/or CSS selector, item ID extraction, media rule (sniff auto-detect / selector / URL pattern), media types allowed, save folder, filename template (`{id}.mp4` default), quality rule, inaccessible timeout, identity rotation (every N successes), skip-existing rule, optional delay between items.
- **Auto-detect:** analyze current listing page — cluster links by URL pattern (e.g. `/video/<number>` vs nav), detect pagination (`/page/<number>`, `?page=`, next link) — propose a config for Brandon to confirm/tweak. Manual pattern/selector entry as escape hatch.
- **Dry run:** preview listing pages, matched item links, IDs, already-saved skips, and detected media on a sample item — downloads nothing.
- **Run:** sequential single visible tab (or background-fetch mode if config chooses it and the site works that way), progress UI (page, item x/y, saved/skipped/inaccessible counts, current ID, identity rotations), pause/resume/stop, screen kept awake, state persisted for resume after stop/restart/identity change.
- **Inaccessible detection:** after navigation/click, if URL hasn't routed to the expected item pattern within the config timeout, mark inaccessible, skip, don't count toward rotation.
- **Logs per run:** counts and IDs only in UI; file logs redacted (no URLs/onions).

### 4.6 Crash handling & diagnostics
- As in §3. Plus an in-app diagnostics screen: app/Gecko/Tor versions, Tor bootstrap state, last crash, log file location, share/copy redacted log, clear logs.

## 5. UI & screenshot QA

Professional and clean everywhere: one design system, consistent spacing/type/icons, no placeholder screens, designed empty/loading/error states for every list and flow.

**QA device profile:** Galaxy S25 (SM-S931U), 1080×2340, ~416 ppi, default resolution/font/display size (confirmed by Brandon). Exact Android density bucket/dp dimensions verified from the device profile at build start, not assumed.

Screenshot QA matrix — every screen and state, light + dark:
- Tor connecting / connected / failed, browser (empty, loading, loaded, error, onion, security-level indicator), tab tray, bookmarks, downloads, media badge + list, settings (Tor/bridges, security level, search, storage), script manager, script editor, script install review, scraper config list/editor, auto-detect review, dry-run preview, crawl progress (running/paused/stopped/complete), crash screen, diagnostics, all dialogs/sheets/menus, empty states.
- Primary pass at fontScale 1.0 / default display size; additional pass at fontScale 1.3 to catch clipping/truncation.
- Tooling: Roborazzi (or Paparazzi) golden screenshots in CI at the S25 profile + emulator instrumentation screenshots for full-activity states (Gecko surface itself excluded/mocked where needed). Goldens reviewed visually — overlap, clipped text, bad wrapping, touch targets <48dp, misalignment are failures, not diffs to rubber-stamp.

## 6. Build, repo, delivery

- New **public** GitHub repo (name proposal: `makoa-browser`), Kotlin/Compose/Gradle project, GitHub Actions CI: build APK (arm64-v8a primary for S25), unit tests, screenshot tests, lint. APK as CI artifact for Brandon to sideload.
- Package name proposal: `com.makoa.browser` (confirm before first build — changing it later breaks updates/data).
- **Signing:** needs a stable key from day one or every CI build with a fresh debug key forces uninstall/reinstall and loses scripts/configs. Proposal: generate a release keystore, store as GitHub Actions secret, Brandon keeps a backup. Needs his explicit go-ahead.
- License: choose at repo creation, compatible with GeckoView (MPL-2.0), Tor (BSD/GPL components), tor-android/IPtProxy. Proposal: MPL-2.0 for app code, third-party notices file. No "Tor" in app name/branding (trademark).
- GitHub access: Brandon's GitHub sign-in in Muse was found expired 2026-12-21; reconnect may be needed before repo creation/push. Verify at build start.
- **One finished APK:** internal milestones build/test in CI only; Brandon receives the complete v1 APK. Risk accepted: S25-specific issues surface late, mitigated by emulator + screenshot QA + automated leak tests.

## 7. Internal build phases (CI only, everything lands in v1)

0. **Spike/feasibility:** pin GeckoView + tor-android + IPtProxy versions; prove SOCKS proxy prefs, built-in extension native messaging, `webRequest` sniffing, dynamic userscript injection, NEWNYM, SAF folder writes, HLS remux path. Kill/adjust any feature the APIs can't support, report before proceeding.
1. **Core:** app shell/design system, Tor service + bootstrap UI, Gecko tabs/address bar, bookmarks, hardening prefs, security levels, New Identity, crash handling. Leak tests (DNS, WebRTC, direct-connection fail-closed).
2. **Media:** sniffer extension, badge/list UI, download manager, direct + HLS download/remux, resume/partial handling.
3. **Scraper:** config model/editor, auto-detect, dry run, crawl state machine (incl. inaccessible + rotation rules), progress UI, resume.
4. **Userscripts:** metadata parser, injection, GM APIs + permissions, manager/editor/import/URL install.
5. **Polish/QA/release:** full screenshot QA matrix, accessibility pass, performance/battery sanity, diagnostics, README/notices, final signed APK + acceptance checklist.

## 8. Testing & acceptance

- Unit tests: config parsing, URL/ID pattern matching, auto-detect clustering, HLS playlist parsing, filename/dedupe, redaction, userscript metadata/GM storage.
- Fixture test site (local/CI): listing `/page/N`, item `/video/{id}`, accessible + inaccessible items, direct MP4, HLS variants, images — scraper must save exactly the accessible set, skip existing, retry partials, rotate identity after 5 successes (mock control port in tests).
- Leak tests: no DNS outside Tor, no WebRTC IP, no direct fetch when Tor down, downloads/scripts/search all proxied, logs contain no URLs/onions.
- Screenshot goldens per §5; CI fails on unreviewed visual diffs.
- Final S25 acceptance (Brandon, one APK): install, bootstrap Tor, browse clearnet + `.onion`, security levels, bookmark, media badge download (direct + HLS), userscript install/edit/run, scraper dry run + real run on his site config, identity rotation, crash log check, light/dark UI pass.

## 9. Open decisions (need Brandon, before/at build start)

1. Approve this plan / amend scope.
2. Package name (`com.makoa.browser`?) and repo name (`makoa-browser`?).
3. Stable signing keystore as GitHub secret — yes/no, and backup.
4. HLS default quality for scraper configs (proposal: highest, per-config override).
5. License choice (proposal: MPL-2.0).
6. App icon direction (Makoa/shark? honu? abstract) — needed for a professional finish.
7. GitHub reconnect if still expired, and confirmation to create the public repo.

## 10. Risks

- GeckoView API limits (proxy prefs at startup, extension APIs, JS policy per site) may force approximations — Phase 0 spike exists to find these before committing.
- Custom-browser fingerprint uniqueness (accepted, §1).
- HLS variants: encrypted/DRM streams, separate audio/video renditions, discontinuities may not remux cleanly; report per-stream failure, never save a corrupt file as complete.
- Tor speed: sequential video downloads over Tor are slow; progress/ETA and resume are essential, parallel mode is explicitly out of scope for v1.
- Upstream churn: GeckoView/Tor updates are frequent; pinned versions + a documented update procedure, no silent auto-updates of the engine.
