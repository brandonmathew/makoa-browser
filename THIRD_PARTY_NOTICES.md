# Third-party notices

**Status: incomplete — not release-ready.** This list must be
completed with full license texts for every bundled native
component before any release beyond the owner's own device.
Versions are pinned in `gradle/libs.versions.toml`; see
`docs/PHASE0.md` for sources. License identifications below are
from each artifact's POM / primary project sources as noted;
where identification is not verified from a primary source, the
row says so instead of guessing.

## Bundled in the APK

| Component | Version | License |
|---|---|---|
| GeckoView (`org.mozilla.geckoview:geckoview-arm64-v8a`) | 162.0.20261218144139 | MPL-2.0 |
| tor-android (`info.guardianproject:tor-android`) | 0.4.9.18.1 | BSD-3-Clause (per its POM; Tor and bundled libraries inside `libtor.so` need their own notices — see gaps) |
| IPtProxy (`com.netzarchitekten:IPtProxy`) | 5.11.0 | MIT + GPL-3.0 + BSD-3-Clause combined artifact — broken down by component below |
| AndroidX / Jetpack Compose | Compose BOM 2026.12.00 | Apache-2.0 |
| AndroidX Room (`room-runtime`, `room-ktx`) | 2.8.5 | Apache-2.0 |
| AndroidX DocumentFile (`documentfile`) | 1.1.0 | Apache-2.0 |
| Kotlin standard library | 2.4.21 | Apache-2.0 |
| kotlinx-coroutines | 1.11.0 | Apache-2.0 |

## IPtProxy 5.11.0, by component

The IPtProxy AAR is a single artifact whose POM lists three
licenses — MIT, GPL-3.0, and BSD-3-Clause — because it bundles
several Go pluggable transports into one native library
(`libgojni.so` in the AAR). The components, identified precisely
so the GPL-3.0 obligation below is attached to the right code:

| Component | Role | License | Source of identification |
|---|---|---|---|
| IPtProxy wrapper (`tladesignz/IPtProxy`) | Kotlin/Java + Go wrapper that embeds the transports for Android/iOS | MIT | POM license entry; upstream repo `github.com/tladesignz/IPtProxy` |
| Lyrebird | Pluggable transports: **obfs4**, **webtunnel**, **meek_lite** | **GPL-3.0** | POM license URL points at `gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/lyrebird` `LICENSE-GPL3` |
| Snowflake | Snowflake pluggable transport | BSD-3-Clause | POM license entry (BSD-3-Clause) |
| DNSTT | DNS-tunnel pluggable transport | **Not verified from a primary source** | See below |

### DNSTT — license not primary-verified

DNSTT is David Fifield's DNS tunnel
(`www.bamsoftware.com/software/dnstt/`). Its license could not
be verified from the primary source during Phase 1 doc work:
the upstream site returned HTTP 403 to the fetch. Secondary
indications — a downstream fork stating the original is
contributed to the public domain, and Go package license
indexing showing CC0-1.0 from a `COPYING` file in a mirror —
suggest public-domain/CC0 terms, but **that is not verified**
and must not be relied on. Before any release beyond the
owner's device, fetch the `COPYING`/license file from the
upstream DNSTT repository (or from the exact source tree
IPtProxy 5.11.0 vendored) and replace this section with the
verified identification. Note the IPtProxy POM's three listed
licenses (MIT/GPL-3.0/BSD-3-Clause) do not include a
public-domain/CC0 entry, which is consistent with DNSTT being
public domain — but consistency is not verification.

### GPL-3.0 obligation (Lyrebird) — flagged

Because Lyrebird is GPL-3.0 and is statically bundled into
`libgojni.so`, distributing the APK triggers GPL-3.0
corresponding-source obligations for the Lyrebird component
(and raises the usual question of what else in the combined
binary those obligations reach). This must be resolved — full
license text included, corresponding source made available in
a GPL-3.0-compliant way, and the interaction with this app's
MPL-2.0 licensing checked — **before any release beyond the
owner's own device**. Sideloading to the owner's phone and
publishing source in this public repo do not by themselves
satisfy a source-offer obligation for a distributed binary.
Do not ship a public APK until this is closed.

## Build / test tooling (not bundled in the APK)

These run at build or test time only and are not distributed
in the APK; listed for completeness, no bundled-notice
obligation attaches to the shipped binary for them.

| Component | Version | License | Notes |
|---|---|---|---|
| KSP (`com.google.devtools.ksp`) | 2.3.16 | Apache-2.0 | Build-time annotation processing; runs the Room compiler. Generated code is app code, not KSP code |
| Room compiler (`room-compiler`) | 2.8.5 | Apache-2.0 | Build-time only, via KSP (no kapt) |
| Roborazzi (test only) | 1.85.0 | MIT | Screenshot tests |
| Robolectric (test only) | 4.18.1 | MIT | Screenshot/unit test sandbox |
| JUnit (test only) | 4.13.2 | EPL-1.0 | Unit tests |

## Known gaps to close before release

- **Full license texts** for every bundled component above are
  not yet included in this repo or the app; identification in
  the tables is not a substitute for the texts where a license
  requires them.
- **Lyrebird GPL-3.0 corresponding source** — see the flagged
  obligation above. This is the single hardest blocker for
  public distribution.
- **DNSTT license** — unverified from a primary source; see
  above.
- Tor itself and its bundled libraries (OpenSSL, libevent,
  zlib, zstd, …) inside tor-android's `libtor.so` need their
  notices; the BSD-3-Clause POM entry covers tor-android, not
  necessarily everything inside the native binary.
- Snowflake's and Lyrebird's transitive Go dependencies inside
  `libgojni.so` have not been inventoried; the POM's three
  licenses are the top-level identification, not a full
  dependency license audit.
- GeckoView's bundled components are covered by Mozilla's own
  `about:license` / MPL-2.0 source availability; confirm the
  required attribution form for a GeckoView-based app.
