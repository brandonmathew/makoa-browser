# Leak / fail-closed audit (Phase 5)

Date: 2027-01-01. Scope: all of `app/src/main` (Kotlin, bridge
extension JS, manifest) and build files. **This is a code audit.**
It proves what the code does; it does not prove device behavior.
Tor/Gecko behavior on Brandon's S25 remains unproven until the
acceptance run (docs/ACCEPTANCE.md). Do not claim device
leak-freedom from this document.

## Proven by code

- **One native socket.** The only `Socket` in the app connects to
  `127.0.0.1:9150` (`downloads/SocksHttp.kt`), SOCKS5 CONNECT
  always with domain-name address type, so DNS/.onion resolution
  happens inside Tor. No `URL`/`HttpURLConnection`/OkHttp/
  WebView/`DatagramSocket`/on-device DNS resolution anywhere.
  Scheme allowlist http/https, TLS endpoint identification on,
  SNI suppressed for `.onion`, Tor-readiness re-checked per
  request including each redirect.
- **Every fetch consumer uses that client:** downloads, scraper
  background fetch, `GM_xmlhttpRequest`, `GM_download`,
  userscript install/@require fetch. Extension JS contains zero
  `fetch`/XHR/WebSocket/EventSource/sendBeacon; GM traffic goes
  over the native port only.
- **Gecko proxy prefs:** manual SOCKS5 `127.0.0.1:9150`, remote
  DNS (both spellings), `no_proxies_on=""`, localhost hijack
  off, TRR mode 5, DNS prefetch/predictor/speculative/
  captive-portal/connectivity off. Torrc: loopback-only SOCKS +
  `SocksPolicy`, `HTTPTunnelPort 0`, `DNSPort 0`, `SafeLogging
  1`, `AvoidDiskWrites 1`. IPtProxy logging disabled.
- **Navigation gates:** top-level loads, window-open, external
  downloads, reload/back/forward all deny unless Tor is ready.
  Only http/https (and `about:blank`) load at all — `tel:`,
  `mailto:`, `intent:`, `file:` etc. can never reach Gecko's
  external-handler behavior or another app (Phase 5 fix; typed
  non-web schemes become DuckDuckGo searches).
- **Proxy-pref verification is fail-closed:** browsing requires
  read-back verification `== true` (pending blocks), the
  readback must cover every critical key (no vacuous pass), and
  the critical list includes socks version/remote-DNS/
  no-proxies/localhost-hijack/WebRTC/navigator/geo (Phase 5).
- **SOCKS port pinned:** ready requires Tor to report exactly
  port 9150; a different reported port is an Error state, never
  silent use of a foreign SOCKS listener (Phase 5).
- **New identity failure is loud:** if NEWNYM cannot be sent,
  Tor state becomes Error and browsing blocks until restart —
  no silent continuation on old circuits after a clear
  (Phase 5).
- **Redirect credentials:** `Authorization`/`Cookie`/
  `Proxy-Authorization` headers are stripped on cross-origin
  redirects and https→http downgrades in the Tor HTTP client
  (Phase 5).
- **No history store:** no history entity; tabs memory-only;
  private-mode sessions; disk cache off; `purgeHistory()` on new
  identity; backup fully excluded (`allowBackup=false` +
  exclude-all rules).
- **Logging:** zero `Log.*`/`println`/`console.*` in main
  sources. File logs always pass through `Redactor` (including
  inside `CrashLog.write` itself, Phase 5), covering URLs,
  onions, bare host/path, IP:port, credentials, bridge lines,
  emails, long tokens. Per-crash files pruned to the newest 10.
- **Permissions deny-by-default:** content/media/Android
  permission delegates reject everything; WebRTC, navigator,
  geo, battery, sensors, vibrator, notifications, push, service
  workers, EME, GMP, Safe Browsing, telemetry prefs off;
  manifest declares no location/camera/mic.
- **Clear-on-exit:** finishing the activity clears site
  data/tabs and stops Tor (Phase 5). Rotation clears nothing.
- **Crash process isolation:** the `:crash` process no longer
  builds engines/DBs or starts the download worker (Phase 5).

## Retention table (what persists on-device, honestly)

"No history" means browsing history/tabs. These feature records
persist until the user deletes/clears them; all are on-device
only and excluded from backup:

| Data | Where | Cleared by |
|---|---|---|
| Bookmarks | Room | delete in UI |
| Download records (URL, variant URL, page title, timestamps) | Room | Remove / Clear finished |
| Scraper site configs (URL patterns) | Room | delete in UI; export is explicit |
| Crawl resume (next listing URL, pending item URLs) | Room | Discard resume / crawl end |
| Userscripts + GM storage + permissions/connect hosts + cached @require | Room | delete script / clear storage / revoke |
| Script console (script's own output, max 500/script) | Room | Clear in script details |
| Bridge lines | SharedPreferences (plaintext, app-private) | edit in Settings |
| Redacted crash/error logs | external files dir | Clear logs in Diagnostics |
| Downloaded files | chosen SAF folder | user file management |

New identity clears cookies/storage/cache/tabs; it does not
delete the records above (they are the user's saved work).
Script console content is shown only in-app and never enters
file logs; a script that logs `location.href` will store that
URL in its console until cleared — that is the script author's
choice, visible and clearable.

## Known limitations / accepted residuals

- GM `@connect` authorization applies to the initial XHR target;
  a redirect to an unapproved host is not re-authorized
  (credential headers are stripped cross-origin; still via Tor).
- No `FLAG_SECURE`: pages appear in recents thumbnails and
  screenshots. Adding it would also block Brandon's own
  screenshots; left as a decision, not silently imposed.
- Swipe-away from recents may not run clear-on-exit; TorService
  may keep running until process death. What private-mode
  GeckoView persists across process death is device-unproven.
- In-flight Gecko subresources are not individually gated when
  Tor stops; they die with the daemon/proxy. Top-level loads
  and all native fetches are gated.
- Bridge lines are plaintext in app-private SharedPreferences
  (no backup). Encrypting them is possible future work.
- Download worker polls its DB every 500 ms while the app
  process lives (idle cost; wakeup-channel refactor deferred).
  GM download completion and scraper waits poll similarly,
  timeout-bounded.

## Device-unproven (acceptance run must check)

- Every Gecko pref exists/takes effect in GeckoView 162
  (critical ones are read back; the rest are asserted only).
- Gecko actually proxying with no DNS/WebRTC/direct leaks
  (check with a leak-test page over Tor vs. known exit).
- `onLoadRequest` firing for link clicks at Safer (inline
  script gap already documented in docs/HARDENING.md).
- tor-android's actual SOCKS port vs. the pinned 9150, and its
  merged-manifest permission/service footprint
  (`WAKE_LOCK`/`FOREGROUND_SERVICE`/`ACCESS_NETWORK_STATE` are
  declared for tor-android; verify in the merged manifest).
- Private-mode persistence across process death; clear-on-exit
  and clear-on-shutdown efficacy.
- Real APK size/startup on the S25 (CI reports size + SHA-256
  per build; native libs dominate — GeckoView + Tor + IPtProxy
  transports; R8 stays off because dex is a small fraction and
  shrinking Gecko/Room reflection surface is untested risk).
