# Release procedure + open decisions

Makoa v1 is for Brandon only, sideloaded. One finished APK.
This document records what must be decided before the final
signed APK is produced, and how updates work after.

**1.0.1 (versionCode 7):** device-proven extension fix.
Brandon's S25 diagnostics on 1.0.0 showed content-script
pages 0 and "no-active-tab": the app never called
`webExtensionController.setTabActive`, and the
private-browsing allowance result was ignored. Both fixed,
snapshot errors now surface instead of being discarded,
bridge extension bumped to 0.5.1. Same signing keystore, so
1.0.1 installs over 1.0.0 keeping bookmarks/scripts/configs.
Retest decides: content-script pages > 0, auto-detect on a
real listing, media badge on a video page.

## Decisions needed from Brandon

1. **Stable signing keystore — DONE 2027-01-01** (Brandon
   approved: "Generate keystore, store in GitHub secrets, send
   me backup"). RSA 4096, alias `makoa`, validity 10000 days,
   DN `CN=Makoa Browser, O=Makoa, C=US` (no personal info).
   Cert SHA-256 fingerprint:
   `AB:15:DC:F5:79:18:8C:CE:82:14:C4:65:D8:EE:23:73:B3:89:78:4A:AA:FC:44:DE:25:F0:71:C1:5F:65:56:FE`
   Backup zip (keystore + README with passwords) delivered to
   Brandon to keep offline; losing it means future APKs cannot
   update the installed app. GitHub Actions secret names:
   `MAKOA_KEYSTORE_BASE64`, `MAKOA_KEYSTORE_PASSWORD`,
   `MAKOA_KEY_ALIAS`, `MAKOA_KEY_PASSWORD`. Signing config reads
   `MAKOA_KEYSTORE_PATH`/`MAKOA_KEYSTORE_PASSWORD`/
   `MAKOA_KEY_ALIAS`/`MAKOA_KEY_PASSWORD` from the environment
   only; CI decodes the base64 secret to a temp file outside the
   workspace, builds `assembleRelease`, verifies with
   `apksigner`, reports size + SHA-256, uploads the release APK,
   and deletes the decoded keystore. If secrets are absent CI
   skips release steps with a notice and stays green on debug.
   No keystore/password material is in this repo.
2. **Final app icon — DONE 2027-01-01.** Abstract teal globe
   with concentric dashed purple/teal onion rings on deep navy
   (#141942); Brandon rejected the shark version — no shark.
   Adaptive icon (navy background layer, globe+rings foreground
   inside the safe zone, monochrome/themed variant, round icon,
   legacy mipmap densities); mask previews (circle/squircle/
   rounded-square) visually verified, rings unclipped.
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

## Producing the final APK

1. Enter the four `MAKOA_*` secrets in GitHub Actions (values
   are in Brandon's backup README / local release-secrets).
   **Done: Brandon entered the secrets on 2027-01-01. Signed
   release verified in CI** — run
   https://github.com/brandonmathew/makoa-browser/actions/runs/53221711794
   (commit `49f2596`): release steps ran (not skipped),
   `assembleRelease` + `apksigner verify` success,
   `makoa-browser-release-apk` artifact uploaded.
   Release APK: 122,739,301 bytes, SHA-256
   `d58aef702a6df5e339a29579a0965259d5a749a08df6abe6bbaefdd1f300c3f0`,
   cert SHA-256 fingerprint
   `AB:15:DC:F5:79:18:8C:CE:82:14:C4:65:D8:EE:23:73:B3:89:78:4A:AA:FC:44:DE:25:F0:71:C1:5F:65:56:FE`.
   Note: the keystore is PKCS12, which has a single password —
   the key entry is encrypted with the store password and any
   distinct key password is ignored by keytool at generation.
   AGP requires keyPassword == storePassword, so the signing
   config uses the store password for both and the
   `MAKOA_KEY_PASSWORD` secret is not needed (it may stay or be
   deleted; the distinct key password in the backup README
   does not apply — use the store password for both locally).
2. CI builds `assembleRelease` (arm64-v8a), verifies with
   `apksigner verify`, reports size + SHA-256, uploads the
   signed APK artifact.
3. Install-test the exact artifact, run docs/ACCEPTANCE.md on
   the S25.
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
