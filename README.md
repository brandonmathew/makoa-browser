# Makoa Browser

A custom Android Tor browser built on GeckoView, with built-in
userscripts, media detection, and a configurable site scraper.
Built for one user, sideloaded; not a Play Store app.

**Status: 1.0.0 release prep (Phase 5).** All v1 features are
implemented and CI-green: tabs, bookmarks, Tor
status/bridges/new-identity, security levels, hardening, media
detection, Tor-only downloading (direct + HLS), the built-in
scraper (saved site configs, auto-detect, dry run, sequential
crawl with identity rotation), Tampermonkey-style userscripts
(metadata/match patterns, GM APIs, manager + code editor,
Tor-only install/update with review), diagnostics with redacted
logs, and screenshot QA of every screen at the target device
profile. CI proves compile/tests/screenshots only —
Tor/Gecko/device behavior is unproven until the on-device
acceptance run ([docs/ACCEPTANCE.md](docs/ACCEPTANCE.md)).
Final signed APK awaits the signing-keystore and icon
decisions ([docs/RELEASE.md](docs/RELEASE.md)).

Docs: [plan](docs/PLAN.md) ·
[hardening parity](docs/HARDENING.md) ·
[leak audit](docs/LEAK_AUDIT.md) ·
[acceptance checklist](docs/ACCEPTANCE.md) ·
[release procedure](docs/RELEASE.md) ·
[changelog](CHANGELOG.md) · phase findings
[0](docs/PHASE0.md) [1](docs/PHASE1.md) [2](docs/PHASE2.md)
[3](docs/PHASE3.md) [4](docs/PHASE4.md) [5](docs/PHASE5.md).

## Anonymity caveat (read this)

Makoa routes everything through Tor, blocks all loads until Tor
circuits are established and proxy prefs are verified, resolves
DNS through Tor, and applies fingerprinting resistance. It
still **cannot blend into the Tor Browser crowd**: a custom
browser is inherently more fingerprintable than stock Tor
Browser, and userscripts/scraper automation make a session more
distinctive, not less. If your safety depends on looking like
every other Tor Browser user, use Tor Browser. Makoa trades
that uniformity for control, knowingly. Scripts win over
anonymity where they conflict; everything else stays as
uniform/hardened as GeckoView permits.

## Features

- **Tor built in** (no Orbot), bridges/pluggable transports
  optional and off by default, new identity, fail-closed
  everywhere: if Tor is not connected and verified, nothing
  loads, downloads, or fetches — ever direct.
- **Security levels** Standard/Safer/Safest; userscript and
  scraper sites visibly require Standard, global level never
  silently changed.
- **No history.** Private-mode sessions, tabs memory-only,
  DuckDuckGo search on submit with no suggestions. Bookmarks,
  scripts, site configs, and download records persist on-device
  (retention table in [docs/LEAK_AUDIT.md](docs/LEAK_AUDIT.md)).
- **Media detection** with badge + list; Tor-only download
  manager: direct resumable files, HLS variants/AES-128/remux
  to MP4, SAF save folder, partials never shown complete.
  DASH is detected/listed; downloading it is not implemented
  and is labeled as such.
- **Built-in scraper:** saved site configs for arbitrary site
  shapes, auto-detect + manual patterns/selectors, dry-run
  preview, JSON import/export, sequential single-visible-tab
  crawl, inaccessible-item skipping, new Tor identity after
  every 5 successful saves, `{id}.mp4` naming, skip complete /
  retry partial, persisted resume. No background running.
- **Userscripts:** Tampermonkey-style metadata/match patterns,
  GM APIs (storage, Tor-only XHR/download, menu commands,
  notifications, clipboard), permission-gated native powers
  (save-to-folder, new identity, media list), in-app editor,
  `.user.js` import, install-from-URL over Tor with review,
  hash-pinned `@require`.
- **Crash handling:** redacted logs (no URLs, onion addresses,
  script contents, or site configs) in the external files dir,
  crash screen with copy/share/restart, diagnostics screen.
- **UI:** one design system, follow-system light/dark,
  screenshot-QA'd at Galaxy S25 profile (1080×2340, default
  resolution/font/display) plus large-font variants.

## Known limitations

- DASH downloading not implemented (detected/labeled only).
- Safer level: inline scripts on an HTTP page reached by link
  click cannot be blocked by request filtering; GeckoView has
  no NoScript-style per-site JS API (docs/HARDENING.md).
- Userscript document-start is approximate (commit-time);
  FormData XHR bodies and `GM_cookie` unsupported, honestly
  reported; runaway synchronous scripts cannot be interrupted.
- Page-initiated downloads re-fetch over Tor; one-time/signed
  URLs may fail on re-fetch.
- Visual tap-to-teach scraper picker is v2.
- arm64-v8a only; minSdk 26; targetSdk 36 (deliberate).

## Building / installing

CI (GitHub Actions) builds a debug-signed arm64-v8a APK on
every push, reports its size + SHA-256, and uploads it as an
artifact. Locally:

```sh
./gradlew assembleDebug        # debug APK
./gradlew recordRoborazziDebug # unit tests + S25-profile screenshots
```

Requires JDK 21 for tests (Robolectric) and Android SDK
platform 37.2 / build-tools 36.0.0 (GeckoView 162 forces
compileSdk 37; see docs/PHASE0.md). Package
`com.makoa.browser`, Kotlin + Jetpack Compose.

Sideload install: transfer the APK to the phone, allow
install-from-source for the file manager, install, then run
[docs/ACCEPTANCE.md](docs/ACCEPTANCE.md). Updates are new APKs
signed with the same key (keeps bookmarks/scripts/configs);
engine/Tor versions are pinned and never update silently, and
there is no in-app update check — nothing phones home.

Release signing is not set up yet: builds are debug-signed
only, and the stable keystore decision is open
(docs/RELEASE.md).

## License

MPL-2.0 — see [LICENSE](LICENSE). Third-party components are
listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md);
public distribution is blocked until its GPL-3.0/source gaps
close. No personal site configs or userscripts are in this
repo; they live on-device only.
