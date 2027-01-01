# Release procedure + open decisions

Makoa v1 is for Brandon only, sideloaded. One finished APK.
This document records what must be decided before the final
signed APK is produced, and how updates work after.

## Decisions needed from Brandon

1. **Stable signing keystore.** Until this exists, CI builds
   are debug-signed and signatures can change between builds,
   forcing uninstall/reinstall and losing scripts/configs.
   Recommended: generate a release keystore, store it in
   GitHub Actions secrets (base64 + passwords), Brandon keeps
   an offline backup. Losing the keystore means future APKs
   cannot update the installed app. Needs Brandon's explicit
   go-ahead; no keystore has been generated.
2. **Final app icon.** Placeholder adaptive icon ships now.
   Options discussed: makoa shark, honu, abstract mark.
   Brandon picks (or supplies artwork — placed byte-identical,
   never processed).
3. **HLS default quality.** Implemented as highest available,
   configurable per site config and per manual download.
   Confirm or change the default.
4. **targetSdk 36 → 37 timing.** compileSdk is forced to 37.2
   by GeckoView/tor-android; target stays 36 deliberately.
   Moving opts into Android 17 behavior changes; do it as its
   own tested step after v1 acceptance, or before if Brandon
   prefers.
5. **`FLAG_SECURE`** (block recents thumbnails/screenshots):
   not imposed; it would also block Brandon's own screenshots.
   Decide yes/no.

## Producing the final APK (once keystore approved)

1. Add signing config reading keystore path/passwords from
   environment (CI secrets), never from the repo.
2. CI builds `assembleRelease` (arm64-v8a), reports size +
   SHA-256, uploads the APK artifact.
3. Verify signature with `apksigner verify`, install-test the
   exact artifact, run docs/ACCEPTANCE.md on the S25.
4. Deliver that one APK to Brandon with its SHA-256.

R8/minify stays off: native libraries (GeckoView, Tor,
IPtProxy) dominate APK size, dex shrinking gains little, and
shrinking the Gecko/Room reflection surface is untested risk.
Revisit only with a device-tested release build.

## Updating pinned components

Versions live in `gradle/libs.versions.toml` and are mirrored
in Settings → Diagnostics (`ComponentVersions`). No silent
engine updates, ever: an update is a new APK.

- **GeckoView:** bump the pin to a current stable arm64
  artifact from Mozilla Maven; re-check `minCompileSdk`,
  experimental pref API, extension APIs; full CI + screenshot
  QA + S25 acceptance spot-check (bootstrap, onion, media,
  script, scraper).
- **tor-android:** re-check coordinates first — the project
  was migrating to Tor Project GitLab and 0.4.9.18.2 was
  advertised but not on Maven Central (0.4.9.18.1 pinned).
  Verify SOCKS port behavior still matches the 9150 pin.
- **IPtProxy:** verify Controller API from the AAR before
  wiring changes; re-check transport licenses (Lyrebird
  GPL-3.0, Snowflake BSD-3-Clause, DNSTT CC0 — see
  THIRD_PARTY_NOTICES.md).
- **Compose/Room/etc.:** bump via version catalog; screenshot
  goldens must be re-reviewed, never rubber-stamped.

## Distribution boundary

Sideload to Brandon's phone only. Public distribution is
blocked until THIRD_PARTY_NOTICES.md gaps close — chiefly
Lyrebird GPL-3.0 corresponding-source obligations and full
license texts for bundled native components.
