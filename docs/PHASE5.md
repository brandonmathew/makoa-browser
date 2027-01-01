# Phase 5 — polish / QA / release prep

Date: 2027-01-01. Version 1.0.0 (versionCode 6), debug signing
only. **CI green proves compile/lint/unit tests/screenshots
only** — Tor/Gecko/device behavior remains unproven until
Brandon's S25 acceptance run (docs/ACCEPTANCE.md). No keystore
generated, no final icon chosen: both need Brandon's explicit
decisions (docs/RELEASE.md).

## Screenshot matrix sweep

All 67 prior goldens visually inspected (contact sheets,
light/dark, fontScale 1.0/1.3, S25 1080×2340 profile): clean,
no overlap/clipping requiring layout fixes. Missing states
added (16 new captures): browser menu (light + dark font-1.3,
incl. script menu command), page loading, page error,
find-no-matches, media-empty dialog, Safest settings,
diagnostics dark font-1.3, About/updates, crawl stopped,
dry-run loading, scraper error, config delete dialog, script
delete dialog, editor discard-changes dialog, bookmarks empty
font-1.3. A second audit-driven batch added 9 more (Tor
Off/Stopping, Safest pill, both-overrides pill font-1.3,
message dialog, script-detail console, install-review bottom,
DRM variant picker, finalizing download). **Final: 92
goldens**, all visually inspected after the full-color-scheme
change (66 changed) and after the pill-row wrap fix. QA fixes
from inspection: duplicated crawl subtitle, diagnostics log
button truncation at font 1.3, override-pill truncation and
media-badge clipping at font 1.3 (label shortened, row wraps),
warning icon on blank page (now neutral search icon; warning
is HTTP-only, padlock HTTPS/onion-only).

Cannot be captured in Robolectric, honestly: real Gecko page
content (shell captures use a placeholder page area), system
SAF folder picker, Android notification-permission prompt,
share-sheet/clipboard system UI, on-screen keyboard over the
script editor, Tor bootstrap against the real network. These
are acceptance-checklist items instead.

## Accessibility

- Contrast computed for design-system pairs: light secondary
  white-on-cyan was 3.36:1 → darkened to 4.7:1. Tor status dot
  colors were <3:1 on dark surfaceVariant → theme-aware dark
  variants. Other text pairs ≥4.5:1 (onSurfaceVariant 5.7–9.9,
  error 6.5/9.5, primary 12.0/7.0).
- Icon buttons carry content descriptions (back, menu, media
  badge with count, bookmark toggle, find controls, delete
  actions); decorative icons beside text labels are null.
- Semantics pass (audit-driven): tab-count button role+label,
  security cards selectable/radio with single focus stop, tab
  cards selectable/tab role, bookmark rows button role,
  switch labels (bridges/scraper/scripts), address + find
  field labels, editor gutter cleared + field labeled, screen
  and section headings, Tor pill + find-result live regions,
  duplicate close/delete labels disambiguated by title.
- Full color scheme specified (no Material baseline lavender
  in dialogs/containers); outline contrast fixed light
  1.6→4.3:1 and dark 2.1→3.8:1; editor light comment/number
  darkened past 4.5:1; media badge primary-colored (not error
  red) and no longer clipped at large font; HTTP clearnet
  shows a warning icon, never a padlock.
- Touch targets: IconButtons are 48dp; chips/buttons follow
  Material defaults; no sub-48dp targets found. Large-font
  (1.3) captures cover the text-heavy screens.
- Extra captures from the audit: Tor Off/Stopping, Safest
  pill, both-overrides pill at font 1.3, message dialog
  (extracted composable), script-detail console section,
  install-review bottom, DRM variant picker, finalizing
  download. Still device-only: real Gecko content/prompts,
  system insets/keyboard/SAF/share surfaces, TalkBack pass.

## Diagnostics completed

Settings → Diagnostics: app/GeckoView/tor-android/IPtProxy/
bridge-extension versions, Tor bootstrap, bridges state (no
addresses), proxy-prefs verified, extension status, security
level, tab/bookmark/script/config/download counts, last crash
(name+date), log location/size, copy/share/clear redacted
logs (clear behind confirmation), script injection proof.
About/updates section: pinned versions, no silent updates, no
in-app update check, anonymity caveat restated.

## Leak / fail-closed audit

Full audit + retention table in docs/LEAK_AUDIT.md. Fixes
landed: proxy-pref gate fail-closed while pending with
full-key readback; http/https-only navigation (no
external-app handoff); SOCKS port pin enforced in readiness;
new-identity failure blocks browsing; redirect credential
headers stripped cross-origin/downgrade; redactor covers bare
hosts/IPs/credentials/bridge lines and `CrashLog.write`
redacts itself; crash files pruned to 10; clear-on-exit
(finish clears site data/tabs, stops Tor); `:crash` process
no longer builds engines or starts the download worker; Tor
stop/restart generation guard; bootstrap polling stops on
error; script hash verdict cached per instance. New unit
tests cover scheme handling, port pin, redirect headers, and
redactor gaps. Device leak-freedom is **not** claimed.

## Performance / battery / size

- Fixed: `:crash`-process engine construction + second
  download poller; bootstrap polling forever on error;
  SHA-256 recomputed per state emission.
- Documented, deferred: download DB poll every 500 ms while
  process lives; eager engine construction at startup;
  root-level flow collection; content-script mutation scans.
- APK size: CI now reports size + SHA-256 per build (notices,
  readable without auth). Native libs dominate (GeckoView +
  Tor + IPtProxy transports, arm64 only); R8 stays off —
  dex is a small fraction and shrinking Gecko/Room reflection
  surface is untested risk. `useLegacyPackaging` doubles
  native libs on disk, required for Tor/PT executables.

## Release prep

README final (features, caveats, limitations, install/update),
CHANGELOG.md, docs/ACCEPTANCE.md (S25 checklist),
docs/RELEASE.md (decisions + signing procedure + component
update procedure), THIRD_PARTY_NOTICES.md updated — DNSTT
license primary-verified as CC0-1.0 from upstream `COPYING`
(Phase 1 had it unverified). Lyrebird GPL-3.0
corresponding-source obligation still blocks public
distribution; sideload-to-owner only.

## Decisions needed from Brandon

1. Stable signing keystore go-ahead (GitHub secrets + his
   offline backup) — blocks final signed APK.
2. Final app icon direction/artwork (placeholder ships now).
3. HLS default quality confirm (highest, configurable).
4. targetSdk 36 → 37 timing.
5. `FLAG_SECURE` yes/no (blocks recents thumbnails and his
   own screenshots).

## CI outcome

Green: run 53198026173
(https://github.com/brandonmathew/makoa-browser/actions/runs/53198026173)
at commit d2b3923 — lint, verify-before-record screenshot
verification (92 goldens), unit tests, debug APK assembly all
pass. Debug APK: 135,177,792 bytes (128.9 MiB, arm64-v8a;
GeckoView native libs dominate), SHA-256
2de1b2d52662735e58dcb020c0d36094ab083bfb45c4e2b190f97d8a95723f3d.
Debug signing only; this is not the final signed APK.
