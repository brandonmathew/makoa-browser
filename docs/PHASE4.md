# Phase 4 — userscripts

Date: 2027-01-01. Scope: Tampermonkey-style metadata + match
patterns, injection via the bridge extension, GM APIs with an
authenticated native boundary, manager/editor/import/URL install
with review, manual update check, permission prompts for
native-power APIs. CI outcome is recorded at the bottom.
**CI green proves compile/tests/screenshots only** — injection in
live Gecko, real Tampermonkey scripts, page-context semantics,
and GM calls against real sites remain device-unproven until an
S25 run. Brandon receives one finished v1 APK, not incremental
builds.

## What was built

- **Metadata parser** (`UserscriptModels.kt`, pure + unit-tested):
  `==UserScript==` block with `@name/@namespace/@version/
  @description/@author/@icon`, `@match/@include/@exclude/
  @exclude-match`, `@run-at` (document-start/end/idle), `@grant`,
  `@require`, `@resource`, `@connect`, `@updateURL/@downloadURL`,
  `@noframes`. Errors carry 1-based line numbers for the editor;
  unknown keys/grants are surfaced, not silently dropped.
  Match-pattern engine (scheme/host/path wildcards, `*.domain`,
  `<all_urls>`, `.onion` hosts) + include/exclude globs and regex
  literals; only http/https URLs ever match — about:, data:,
  blob: and extension pages never get userscripts.
- **Injection** (bridge background): enabled scripts are synced
  from native (source + cached requires + storage snapshot) and
  injected per tab/frame/navigation at their run-at timing
  (webNavigation committed/DOMContentLoaded/completed, SPA
  history updates, already-loaded tabs on sync). Wrapper code
  runs in the extension's **isolated content-script world**:
  DOM is shared with the page, JS globals are not;
  `unsafeWindow` is the page window (`wrappedJSObject`), and
  script code is evaluated with GM APIs, a capturing `console`,
  and window/document/location as scope parameters so script
  globals do not leak to the page. This is close to Tampermonkey
  semantics but **not the page realm** — libraries that assume
  `window === unsafeWindow` or page-global definitions may need
  `unsafeWindow` explicitly. `@grant none` scripts get true
  page-realm injection via a script element, with no GM APIs,
  matching Tampermonkey. Document-start timing is approximate:
  injection happens on navigation commit, which can be after
  the page's earliest inline scripts (GeckoView exposes no
  pre-commit injection hook to extensions in this design).
- **Security levels:** a script-matched site requires Standard,
  visibly — shell pill "Standard (script)" (or
  "Standard (scraper+script)"), global level never silently
  changed, extension script-request blocking and media
  tap-to-play exempt script sites via native-supplied match
  regexes + the background registry. Entering a script site at
  Safest (or Safer over http) auto-reloads once with JS allowed
  for that load. Other sites keep the user's chosen level.
- **GM APIs:** `GM_setValue/getValue/deleteValue/listValues`
  (per-script Room storage; getValue is synchronous from the
  injection-time snapshot, writes persist async and update the
  local cache — cross-tab consistency is eventual),
  `GM_addValueChangeListener` (same-tab), `GM_xmlhttpRequest`
  (Tor-only client, methods/body, headers, responseType
  text/json/blob/arraybuffer, onload/onerror/ontimeout/
  onprogress/onreadystatechange, abort; FormData bodies are
  honestly unsupported), `GM_download` (Phase 2 download
  manager + SAF folder, progress/load/error), `GM_openInTab`
  (active/background + close), `GM_addStyle`,
  `GM_notification` (Android notification), `GM_setClipboard`,
  `GM_log` + console capture per script, `GM_info`,
  `GM_registerMenuCommand` (surfaced in the browser menu for
  the current page), `GM_getResourceText/URL`. Promise-style
  `GM.*` aliases included. `GM_cookie` throws an honest
  unsupported error (private-mode isolation). Makoa extras,
  permission-gated: `Makoa_newIdentity`,
  `Makoa_getDetectedMedia`.
- **Authentication boundary** (the security core): each
  injection gets a random 128-bit token held only in the wrapper
  closure in the isolated world — page JS cannot see the
  wrapper or token. GM calls go content → bridge background,
  which validates sender tab/frame/script/token against its
  injection registry and asserts script identity itself (payload
  scriptId is never trusted), then forwards over the native
  port. Native accepts GM calls **only** on that background
  port — `sendNativeMessage` GM attempts from content scripts
  are dropped in GeckoEngine — and re-checks enabled state,
  pinned hash, grants, native permissions, and @connect rules
  (`GmCallAuthenticator`, unit-tested incl. channel rejection).
  Residual, documented: content scripts of one extension share
  an isolated global in Gecko, so a malicious *userscript*
  (user-installed trusted code) could try to interfere with
  another script's wrapper; tokens are never globals and
  responses are token-checked, but scripts are not sandboxed
  from each other the way they are from the page.
- **Permissions:** native powers (save-to-folder via
  GM_download, new identity, detected-media list,
  notifications) and cross-origin XHR hosts not in `@connect`
  prompt on first use: Allow once / Always allow / Deny.
  Always-approvals persist per script and are revocable in
  script details. Same-origin and `@connect`-listed XHR never
  prompts. Android `POST_NOTIFICATIONS` is runtime-requested
  from script details; without it GM_notification fails with a
  clear error.
- **@require/@resource:** fetched **over Tor only** at
  install/update/editor-save time, size-capped (2 MB each,
  8 MB total), SHA-256 hash-pinned, cached on-device, listed in
  install review with size + hash. Never fetched direct, never
  silently re-fetched at runtime; a require URL returning a web
  page fails the install. Script source itself is hash-pinned;
  a stored source that no longer matches its hash will not run.
- **Manager/editor/install UI:** script list (name/version/
  matches/run-at, enable switch, edit/details/update/delete),
  details (about, grants incl. unknown-grant warning, requires,
  native permissions + connect approvals with revoke, GM
  storage viewer/clear, per-script console, notification
  permission state), code editor (JS syntax highlighting, line
  numbers, find/replace with match count, horizontal scroll for
  long lines, metadata validation errors by line, unsaved-
  changes guard), import `.user.js` via SAF, install from URL
  fetched over Tor with install-review screen (origin, matches,
  grants, native powers, @connect, requires with hashes, source
  preview + hash, added-grants/hash-changed warnings on
  update), manual update check (fetch updateURL/downloadURL
  over Tor, version compare, review before applying; same
  version + same hash reports up-to-date).
- **Safety:** scripts on-device only; install/import size caps
  (2 MB source); script contents and console output never reach
  file logs (redactor + counts/IDs only); script errors surface
  in the in-app console and to the script, never crash the
  browser; GM call timeouts where the API has them (XHR
  timeout, permission prompt 120 s deny). A runaway synchronous
  script cannot be timed out from outside its JS thread —
  documented limitation, same as desktop userscript managers.

## Screenshot QA

New goldens: manager (list, empty dark, dark fontScale 1.3 with
install-URL dialog, Tor-off), editor (light, dark fontScale 1.3
with find/replace, metadata errors), details (light, dark
fontScale 1.3), install review (light, dark fontScale 1.3),
install loading, install failed dark, permission dialog, shell
Standard (script) pill — S25 profile, light + dark, visually
reviewed before committing.

## Tests

New unit tests: metadata parsing (all fields, line-numbered
errors, missing block, grant-none combination, oversize, bad
@require), match patterns (scheme/host/path, onion, excludes,
regex conversion), include/exclude globs + regex literals,
@connect rules + same-origin, authenticator boundary (content
channel rejected, disabled/missing-grant/grant-none/unknown
method denied, permission + connect gates), storage/permission
isolation model, require hash pinning + install-review model
(added grants, hash change), version compare, override regexes.
The pure-logic subset was also compiled and run standalone in
the authoring VM (13 tests, all pass; the Room-record isolation
test runs in CI).

## Proven vs unproven

**Proven by CI (final run below):** compiles, lint, unit tests,
screenshot verify/record, debug APK assembly.

**Unproven until device:** injection timing/semantics in live
Gecko (isolated world, unsafeWindow, document-start races,
SPA re-injection, subframes), real Tampermonkey scripts from
the wild (library @requires, GM API edge cases), GM calls
end-to-end (XHR/download/notification/menu), permission prompt
flow, editor usability with the on-screen keyboard, Safest
auto-reload behavior, S25 density confirmation.

## Blockers / open decisions (unchanged)

- Stable signing keystore (GitHub secret + owner backup) — still
  pending; debug signing only, no secrets in repo.
- Final app icon — placeholder.
- DASH downloading — still deferred, honestly labeled.
- Visual tap-to-teach scraper picker — v2, per plan.
- IPtProxy GPL-3.0 / DNSTT license items in
  THIRD_PARTY_NOTICES.md still gate release beyond the owner.

## Next step

Phase 5 (polish/QA/release): full screenshot-QA matrix sweep,
accessibility pass, performance/battery sanity, diagnostics
screen completion, README/notices finalization, signing-key
decision, final APK + S25 acceptance checklist.

## CI outcome

Green: run 53186136746
(https://github.com/brandonmathew/makoa-browser/actions/runs/53186136746)
on commit e804dd2 — compile, lint, unit tests, screenshot
verify against 67 committed goldens (51 prior + 16 new,
all visually reviewed), debug APK assembly. Earlier Phase 4
runs failed only on missing new goldens and one Roborazzi
idle timeout capturing the install-URL dialog window (focused
text-field cursor blink); fixed by capturing the dialog body
on a themed surface. No tests or lint were disabled.
