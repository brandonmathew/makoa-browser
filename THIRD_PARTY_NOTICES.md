# Third-party notices

**Status: Phase 0 stub — incomplete.** This list must be completed
with full license texts for every bundled native component before
any release beyond the owner's own device. Versions are pinned in
`gradle/libs.versions.toml`; see `docs/PHASE0.md` for sources.

| Component | Version | License (per its POM) |
|---|---|---|
| GeckoView (`org.mozilla.geckoview:geckoview-arm64-v8a`) | 162.0.20261218144139 | MPL-2.0 |
| tor-android (`info.guardianproject:tor-android`) | 0.4.9.18.1 | BSD-3-Clause |
| IPtProxy (`com.netzarchitekten:IPtProxy`) | 5.11.0 | MIT, GPL-3.0, BSD-3-Clause |
| AndroidX / Jetpack Compose | Compose BOM 2026.12.00 | Apache-2.0 |
| Kotlin standard library | 2.4.21 | Apache-2.0 |
| kotlinx-coroutines | 1.11.0 | Apache-2.0 |
| Roborazzi (test only) | 1.85.0 | MIT |
| Robolectric (test only) | 4.18.1 | MIT |
| JUnit (test only) | 4.13.2 | EPL-1.0 |

Known gaps to close before release:

- Tor itself and its bundled libraries (OpenSSL, libevent, zlib,
  zstd, …) inside tor-android's `libtor.so` need their notices.
- IPtProxy bundles Lyrebird/obfs4, Snowflake, and DNSTT; the
  GPL-3.0 component(s) need exact identification and corresponding
  source obligations checked.
- GeckoView's bundled components are covered by Mozilla's own
  `about:license` / MPL-2.0 source availability; confirm the
  required attribution form for a GeckoView-based app.
