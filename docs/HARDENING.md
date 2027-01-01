# Hardening — Tor Browser parity checklist

Status date: 2027-01-01 (Phase 1). This is the honest parity
checklist required by `docs/PLAN.md` §4.2: every Tor Browser
protection Makoa aims at, how it is meant to be achieved in
GeckoView, and where the gaps are.

**Nothing in this document is device-verified.** Phase 0 proved
compile/lint/unit/screenshot tests in CI only (see
`docs/PHASE0.md`); the first S25 run is still the real behavior
test. Statuses below describe **Phase 1 implementation intent** —
what the code is being built to do — not measured behavior.
Pref names are the Firefox/Gecko names the Phase 0 spike wired
through the runtime config file + `GeckoPreferenceController`
read-back; each one still needs confirmation that it exists and
takes effect in GeckoView 162 on device. A pref that Gecko
silently ignores is a gap, not a protection, and this file must
be updated when device checks prove or disprove each row.

## Status legend

| Status | Meaning |
|---|---|
| Implemented (intent) | Mechanism exists in GeckoView/prefs and Phase 1 wires it; device-unproven |
| Approximated | Closest GeckoView equivalent; measurably weaker or coarser than Tor Browser |
| Planned | Designed, not yet wired in Phase 1 core |
| Impossible in GeckoView | No API/pref reaches Tor Browser behavior; documented so the claim is never made |

## The accepted caveat, up front

**Makoa cannot blend into the Tor Browser crowd.** Tor Browser's
anonymity set is millions of near-identical browsers. Makoa is a
custom GeckoView app on one phone, with userscripts and a scraper
that Brandon explicitly prioritized over uniformity ("scripts
win", `docs/PLAN.md` §1). Even with every row below implemented,
the combination of engine version, viewport, installed script
behavior, and browsing patterns is far more fingerprintable than
stock Tor Browser. This checklist is a uniformity floor — do not
weaken it casually — not an equivalence claim.

## Checklist

### Network / proxying

| Protection | Status | Mechanism | Honest gap |
|---|---|---|---|
| All traffic via Tor SOCKS5 | Implemented (intent) | Prefs `network.proxy.type=1` (manual), `network.proxy.socks=127.0.0.1`, `network.proxy.socks_port=9150`, `network.proxy.socks_version=5`, set in runtime config YAML and re-asserted + read back via `GeckoPreferenceController` (experimental API in 162); torrc pins loopback SOCKS with `SocksPolicy` | GeckoView has **no public proxy API**; the config-file mechanism originated as a debug/automation contract. If a future GeckoView ignores it, read-back must catch that and block loads. Extensions, downloads, and script `GM_xmlhttpRequest` must each be audited to use the same path — a single direct fetch breaks the model |
| Remote DNS through Tor | Implemented (intent) | `network.proxy.socks_remote_dns=true`; `network.proxy.no_proxies_on=""` (no bypass list, not even localhost) | Depends on the SOCKS prefs above actually applying. DNS leak test on device is mandatory before trusting this |
| DNS-over-HTTPS off | Implemented (intent) | `network.trr.mode=5` (TRR fully off) | DoH would bypass Tor DNS or leak queries to a resolver; off is the only correct setting here. Confirm no Android Private DNS interaction at OS level (outside app control) |
| DNS prefetch / predictor / speculative connect off | Implemented (intent) | `network.dns.disablePrefetch=true`, `network.predictor.enabled=false`, speculative-parallel-limit prefs at 0 | Pref names/effect in 162 unconfirmed; these are leak-class features (connections to sites never visited) |
| Fail-closed when Tor is down | Implemented (intent) | Navigation delegate denies every top-level load until Tor reports bootstrapped and proxy prefs verify (`about:` exempt); no clearnet fallback anywhere, downloads included | Subresource/extension/download paths must be tested individually — blocking top-level navigation alone does not prove nothing else egresses. Tor dying mid-session must re-block, not just initial bootstrap |
| Bridges / pluggable transports | Planned | IPtProxy 5.11.0 (obfs4/webtunnel/meek_lite via Lyrebird, Snowflake, DNSTT), default off, user-pasted bridge lines | Phase 0 pinned the dependency but did **not** start transports; `IPtProxy.Controller` API unverified from the AAR. Default-off means default users get plain Tor entry guards |
| Captive portal detection off | Implemented (intent) | `network.captive-portal-service.enabled=false`, canonical URL emptied | Captive-portal probes are direct clearnet requests that reveal presence on a network; must confirm GeckoView even runs the service before claiming the pref matters |

### Fingerprinting

| Protection | Status | Mechanism | Honest gap |
|---|---|---|---|
| Resist Fingerprinting (RFP) | Implemented (intent) | `privacy.resistFingerprinting=true` | RFP in a custom GeckoView app is not RFP in Tor Browser: Tor Browser ships additional patches (e.g. standardized window sizes, font bundle, spoofed values tuned to its crowd). Makoa gets stock Gecko RFP behavior, whose spoofed values may themselves be unusual on Android |
| Letterboxing | Approximated | `privacy.resistFingerprinting.letterboxing=true` | **Mobile limits:** letterboxing buckets window size to standardized steps, but a phone viewport (360×780 dp at the S25 profile), on-screen keyboard resizing, rotation, and split-screen all shrink the anonymity set and may produce sizes few Tor Browser users share. Desktop Tor Browser letterboxing parity is not achievable on a phone form factor; at best this rounds dimensions instead of exposing exact ones. Visual cost (margins) vs benefit must be judged on device |
| Standardized user agent | Approximated | RFP's UA spoofing, plus `general.useragent.override` only if RFP's value proves wrong on device | RFP spoofs a desktop-class UA in some contexts; a desktop UA with mobile viewport/touch is itself a distinguishing combination. Tor Browser Android has its own standardized UA that Makoa cannot honestly copy without also matching everything else it implies. Desktop-site toggle intentionally breaks standardization per tab |
| Font / language restriction | Approximated | `intl.accept_languages=en-US, en`; RFP font visibility restrictions; downloadable-font controls at higher security levels (below) | No bundled Tor Browser font set; the S25's system fonts are what sites can probe. Accept-language is standardized, but that also means it does not match a user who would otherwise present differently — uniformity chosen over correctness |
| Canvas | Approximated | RFP canvas protections (randomization / extraction resistance in stock Gecko) | Tor Browser adds a per-site canvas-extraction permission prompt; GeckoView exposes no equivalent prompt surface. Whether stock RFP canvas behavior in 162 matches Tor Browser's is unmeasured |
| WebGL | Approximated | RFP WebGL parameter spoofing; `webgl.disabled` available as a stricter option if adopted at Safest | GPU/renderer strings on a Galaxy S25 are a small anonymity set no matter what is spoofed. Full disable breaks sites and is itself a signal; current intent is RFP spoofing at Standard, stricter handling tied to security levels is planned, not wired |
| Fingerprint uniqueness overall | Impossible in GeckoView | — | See the caveat at the top. Custom browser + userscripts + scraper behavior = a unique fingerprint class. No pref fixes this; it is the accepted tradeoff |

### Cookies / storage / isolation

| Protection | Status | Mechanism | Honest gap |
|---|---|---|---|
| First-party isolation / total cookie protection | Approximated | Gecko Total Cookie Protection via `network.cookie.cookieBehavior=5` (partitioned cookies) and/or ContentBlocking settings; private-mode sessions | Tor Browser historically used first-party isolation (`privacy.firstparty.isolate`), which is stricter and differently shaped than TCP partitioning. Enabling FPI on modern Gecko can break sites and interacts with TCP; Phase 1 intent is TCP-style partitioning as the maintained Gecko mechanism. This is **not** identical isolation semantics and must not be described as FPI |
| Tracking protection / ETP strict | Implemented (intent) | `GeckoRuntimeSettings` ContentBlocking: enhanced tracking protection at strict level, anti-tracking / fingerprinting / cryptomining categories (`privacy.trackingprotection.*` pref family as backstop) | Blocklists are Mozilla's, fetched/updated by Gecko — list updates themselves are network traffic that must go through Tor or not happen. ETP strict can break sites; per-site exceptions, if added, weaken uniformity |
| Private mode, no history | Implemented (intent) | Every `GeckoSession` created with `usePrivateMode(true)`; no history table in Room, no autocomplete from history; bookmarks/scripts/configs are the only persisted browsing-adjacent data | "Private mode" is Gecko's session isolation, not a guarantee about every cache: confirm on device that closing the app leaves no site storage, cache, or form data. Bookmarks themselves are persistent user data (accepted, per plan) |
| Clear on New Identity | Implemented (intent) | Tor control `SIGNAL NEWNYM` **plus** app-coordinated clearing: cookies/site storage/cache via Gecko storage controller, close/reset tabs | NEWNYM alone clears nothing in the browser (Phase 0 finding). Order matters (clear state, then new circuit, or sites re-link old cookies to the new circuit). Scraper identity rotation every 5 saves depends on this being complete; partial clearing silently links identities |
| Service workers | Approximated | Private-mode sessions restrict service worker persistence; `dom.serviceWorkers.enabled=false` is the hard-off option | Tor Browser's posture has varied by level/version. Hard-off breaks PWAs/offline sites; private-mode-only restriction may still allow a worker to persist for the session and act as a supercookie within it. Phase 1 must pick and document one; currently intent, not measured |
| Referrer trimming | Implemented (intent) | `network.http.referer.trimmingPolicy` / cross-origin trimming prefs (`network.http.referer.XOriginTrimmingPolicy`) set to trim to origin cross-site | Exact pref combination in 162 unconfirmed. Userscripts/scraper requests must not re-add full referrers |

### Permissions / sensors / media

| Protection | Status | Mechanism | Honest gap |
|---|---|---|---|
| WebRTC off | Implemented (intent) | `media.peerconnection.enabled=false` | WebRTC is the classic IP-leak vector; off is non-negotiable at every level. Cost: no WebRTC calls/sites, and Snowflake-as-proxy (being a proxy for others) is out of scope. Confirm no mDNS/host candidate exposure remains via other APIs |
| Geolocation deny | Implemented (intent) | `geo.enabled=false`, `permissions.default.geo=2` (deny), session permission delegate denies by default | Delegate must deny even if a pref is ignored — belt and braces, device test required |
| Camera / microphone deny | Implemented (intent) | `permissions.default.camera=2`, `permissions.default.microphone=2`, permission delegate denies; no Android `CAMERA`/`RECORD_AUDIO` permission requested by the app | If the app never holds the Android permission, Gecko cannot grant it — strongest form. Any future per-site prompt feature reopens this and needs explicit design |
| Sensors / battery deny | Implemented (intent) | `dom.battery.enabled=false`; device sensor APIs restricted via prefs + permission delegate | Accelerometer/gyroscope access via generic sensor APIs is a fingerprinting and side-channel surface; coverage of every sensor interface in 162 is unconfirmed |
| DRM / EME off | Implemented (intent) | `media.eme.enabled=false`; no Widevine CDM provisioning | DRM modules phone home for licenses and fingerprint devices. Off means DRM streaming sites will not play — accepted |

### Security levels (Standard / Safer / Safest)

Tor Browser levels are enforced largely by NoScript and bundled
patches. Makoa approximates them with prefs + the built-in
extension; the approximation is real and the gaps below are the
point of this section.

| Protection | Status | Mechanism | Honest gap |
|---|---|---|---|
| Standard | Implemented (intent) | All features enabled, hardening floor above still applies | Standard in Makoa ≠ Standard in Tor Browser (see uniqueness caveat) |
| Safer: JS off on non-HTTPS | Approximated | Built-in extension policy + pref changes on level switch | Per-site/per-scheme JS control is exactly what GeckoView does not expose cleanly; see NoScript gap below |
| Safer/Safest: media tap-to-play | Approximated | Autoplay blocking prefs (`media.autoplay.default`, `media.autoplay.blocking_policy`) | Tor Browser's click-to-play covers more media/plugin surface than autoplay policy alone; some autoplaying media may still load (network fingerprint) even if it does not play |
| Safer/Safest: fonts/math restriction | Approximated | `gfx.downloadable_fonts.enabled=false`, `browser.display.use_document_fonts=0`, `mathml.disabled=true` at stricter levels | Pref effect in GeckoView 162 unconfirmed; disabling downloadable fonts changes rendering visibly and is itself level-revealing (true in Tor Browser too) |
| Safest: JS off everywhere | Approximated | `javascript.enabled=false` (global pref) at Safest | Global pref is all-or-nothing and may need a runtime restart to apply cleanly; per-site exceptions (scraper/userscript sites force Standard) cannot be expressed with a global pref — those sites must run under Standard with the UI saying so, never a silent downgrade |
| NoScript parity | Impossible in GeckoView | Built-in extension can block external script loads (`webRequest`) and inject policy | **Inline scripts cannot be reliably blocked** by an extension: inline `<script>` runs before/without a network request to intercept, and CSP injection via header rewriting is racy and incomplete. Tor Browser + NoScript blocks inline script execution per site; Makoa cannot honestly claim that. Safer/Safest JS policy is therefore weaker than Tor Browser's, especially against inline-script attacks on allowed/HTTPS sites |
| Scraper/userscripts force Standard | Implemented (intent) | Level indicator in UI ("Standard (script)" / "Standard (scraper)" pill); script-matched and scraper sites run at Standard explicitly via extension exemptions (Phase 3/4) | This is a deliberate, visible weakening for those sites — scripts win. A site that is both script-matched and sensitive gets Standard protections only |

### Browser chrome / services

| Protection | Status | Mechanism | Honest gap |
|---|---|---|---|
| HTTPS-only (clearnet), not onion | Implemented (intent) | `dom.security.https_only_mode=true` (+ private-mode variant), `.onion` allowlisted as secure context (`dom.securecontext.allowlist_onions`, `network.dns.blockDotOnion=false`) | HTTPS-only upgrade behavior for onion addresses must be tested: forcing HTTPS on `.onion` breaks onion services, and exempting them must not exempt clearnet lookalikes. Safer level's "JS off on non-HTTPS" interacts with this |
| Safe Browsing off | Implemented (intent) | `browser.safebrowsing.malware.enabled=false`, `browser.safebrowsing.phishing.enabled=false`, download-protection lookups off | Safe Browsing lookups leak visited URLs/hashes to a third party — off is correct for Tor use, at the cost of no phishing/malware warnings. Confirm GeckoView does not perform its own list updates in the background |
| Search suggestions off | Implemented (intent) | DuckDuckGo search with no suggestion endpoint called; `browser.search.suggest.enabled=false`, address-bar suggestion prefs off; no history to suggest from | App-side discipline, not just prefs: the address bar must never send keystrokes anywhere. Any future autocomplete feature reopens a keystroke leak |
| Telemetry off | Implemented (intent) | `toolkit.telemetry.enabled=false`, data-reporting/health-report prefs off, Normandy/Shield/discovery off | GeckoView may have its own telemetry surface distinct from desktop Firefox prefs; confirm no pings egress (and that anything that does, goes through Tor — though off means off, not proxied) |
| Punycode display | Implemented (intent) | `network.IDN_show_punycode=true` | Shows `xn--` form to defeat homograph spoofing; costs readability of legitimate IDNs. Confirm the address bar UI actually renders what Gecko returns and does not re-decode it |
| Update checks | Planned | No silent engine auto-update; pinned GeckoView/Tor versions, documented manual update procedure | Any future in-app update check is a network request that must go through Tor and must not become a version-fingerprint beacon |

## What would change these statuses

1. **First S25 run** against the diagnostics card: Tor bootstrap,
   proxy-prefs read-back = verified, bridge extension installed,
   measured display density. Rows above stay "intent" until then.
2. **Leak tests** (plan §8): DNS outside Tor, WebRTC IP, direct
   fetch with Tor down, downloads/scripts/search all proxied,
   logs free of URLs/onions. Each passing test upgrades its row
   from intent to measured; each failure is a bug, not a doc edit.
3. **Fingerprint self-check** against a public test page over Tor,
   compared with Tor Browser Android on the same device — the
   differences found go in this file, verbatim.
4. **Pref audit per GeckoView bump:** prefs are renamed/removed
   upstream without notice; every pin bump re-checks this table.
