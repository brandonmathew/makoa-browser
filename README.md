# Makoa Browser

A custom Android Tor browser built on GeckoView, with built-in
userscripts, media detection, and a configurable site scraper.

**Status: Phase 0 spike. This is not a usable browser yet.** The
current code proves the risky foundations — Tor bootstrap with
fail-closed browsing, GeckoView proxy/hardening prefs, a built-in
WebExtension bridge for media sniffing and script injection, crash
handling with redacted logs, and screenshot QA at the target
device profile. Tabs, bookmarks, downloads, the script editor, and
the scraper are later phases. See [docs/PLAN.md](docs/PLAN.md) for
the full plan and [docs/PHASE0.md](docs/PHASE0.md) for what Phase 0
verified, what it pinned, and what is still unproven.

## Anonymity caveat (read this)

Makoa routes everything through Tor, blocks all loads until Tor
circuits are established, resolves DNS through Tor, and applies
fingerprinting resistance. It still **cannot blend into the Tor
Browser crowd**: a custom browser is inherently more
fingerprintable than stock Tor Browser, and userscripts/scraper
automation make a session more distinctive, not less. If your
safety depends on looking like every other Tor Browser user, use
Tor Browser. Makoa trades that uniformity for control, knowingly.

## Design rules

- **Fail closed.** No browsing, search, script request, or download
  ever goes direct. If Tor is not connected, nothing loads.
- **No history.** Private-mode sessions only; bookmarks, scripts,
  and site configs persist, browsing history does not.
- **No search suggestions** (they leak keystrokes). DuckDuckGo on
  submit only.
- **Redacted logs.** Crash reports never contain URLs, onion
  addresses, script contents, or site configs.
- **No personal data in this repo.** Site configs and userscripts
  live on-device only.

## Building

CI (GitHub Actions) builds a debug-signed arm64-v8a APK on every
push and uploads it as an artifact. Locally:

```sh
./gradlew assembleDebug        # debug APK
./gradlew recordRoborazziDebug # unit tests + S25-profile screenshots
```

Requires JDK 17 and Android SDK platform 37 / build-tools 36.0.0
(GeckoView 162 forces compileSdk 37; see docs/PHASE0.md).
minSdk 26 (GeckoView floor), package `com.makoa.browser`,
Kotlin + Jetpack Compose, follow-system light/dark theme.

Release signing is not set up yet: Phase 0 is debug-signed only,
and the stable keystore decision is still open (docs/PHASE0.md).

## License

MPL-2.0 — see [LICENSE](LICENSE). Third-party components are
listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
