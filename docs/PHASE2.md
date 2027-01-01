# Phase 2 — media detection + downloading

Date: 2027-01-01. Scope: sniffer refinement, badge list with
quality/variants, download manager over Tor, direct + HLS
downloading, SAF save folder, progress/pause/resume, partial-file
handling. CI outcome is recorded at the bottom.
**CI green proves compile/tests/screenshots only** — real Tor
downloads, HLS streams, SAF providers, and remuxing remain
device-unproven until an S25 run. Brandon receives one finished
v1 APK, not incremental builds.

## What was built

- **Sniffer refinement:** per-tab attribution is now exact in the
  common case. Content-script reports go straight to native via
  `sendNativeMessage`, and background `webRequest` detections are
  relayed through the originating tab's content script, so the
  native `MessageSender.session` identifies the exact
  GeckoSession/tab (API verified in the GeckoView 162 sources
  jar: `WebExtension.MessageSender.session`). Fallback when no
  content script answers (JS off at Safest, about: pages):
  page-URL match, then active tab. Dedupe merges repeat
  detections and enriches metadata instead of duplicating.
  Metadata: kind (direct/HLS/DASH/image/audio/subtitle), URL,
  MIME type, size when the server sends one, page title. MSE
  `blob:` players are detected and labeled in-page streams; the
  downloadable entry is the HLS/DASH playlist their network
  requests reveal. Subtitle tracks are reported.
- **Badge + media list:** per-tab badge count (Phase 1) now opens
  a real media list: kind, URL, size/MIME, Download / Copy URL /
  Open per item, DASH labeled "download not supported yet",
  blob/MSE labeled with guidance. No popups.
- **Variant picker:** HLS Download fetches the master playlist
  over Tor and lists variants best-first (resolution, bitrate,
  fps, separate-audio note); user picks, default
  ordering puts highest quality first. Loading and failure
  states are designed; DRM masters say so instead of offering a
  download that cannot work.
- **Download manager, Tor only:** a purpose-built HTTP/1.1
  client (`TorHttpClient`) whose only socket is to the loopback
  Tor SOCKS5 proxy, always CONNECTing by domain name (address
  type 0x03) so DNS — including `.onion` — resolves inside Tor.
  There is no direct-connection code path. Tor readiness is
  checked before every request including redirects and segments;
  Tor loss pauses the download with an honest error. Sequential
  queue, progress/speed/ETA, pause/resume/cancel/retry, completed
  list with Open, clear-finished (records only, files kept).
  Records persist in a separate Room database
  (`makoa-downloads.db`, user-clearable, no page URLs stored —
  not browsing history). Interrupted downloads recover as
  Paused on restart.
- **Direct downloads:** resumable Range requests (restart
  honestly if the server ignores Range; 416 = already complete),
  filename from Content-Disposition (incl. RFC 5987) > URL >
  fallback, sanitized against traversal/illegal chars, collision
  handling `name (1).ext`, 200/content-type verification (an HTML
  login/error page for a media download is a failure, not a
  saved "video"), size verification before completion.
- **HLS:** master/media playlist parsing (variants, audio
  renditions, byte ranges, EXT-X-MAP init segments,
  discontinuities, live detection), AES-128 segment decryption
  (explicit IV or media-sequence IV), per-segment retry (3,
  backoff) with partial-segment truncation, resume from a
  persisted segment/byte sidecar, separate audio rendition
  downloaded and muxed with video. Remux to MP4 via platform
  `MediaExtractor`/`MediaMuxer` (no transcoding). If remux is
  impossible for a TS stream, the file is saved as `.ts` and
  labeled in Downloads; separate-audio remux failure fails the
  download with partials kept rather than saving silent video.
  Live playlists and DRM (SAMPLE-AES/key formats) are detected
  and reported, never saved corrupt-as-complete.
- **DASH:** detected and listed; manifest inspection parses
  representations and DRM for honest labeling. DASH
  download/remux is **not implemented** in Phase 2
  (SegmentTemplate/Timeline + adaptation sets need their own
  pipeline) — the UI and engine say so instead of faking it.
- **Save folder:** SAF folder picker with persisted grant;
  default is the app external Downloads folder. Partials always
  live in app-private storage (reliable append/resume); on
  verified completion the file is streamed (never whole-file in
  memory) to the chosen folder under a unique name, and only
  then is the partial deleted. Completed files open via
  FileProvider (app folder) or the SAF document URI.
- **Page-initiated downloads:** Gecko `onExternalResponse` hands
  the URL to the download manager (re-fetched over Tor SOCKS,
  resumable). Known limitation: one-time/signed URLs that expire
  after Gecko's fetch may fail on re-fetch; the Gecko body
  stream is not consumed directly.
- **Redacted logging:** download failures log through
  `CrashLog.logError` + `Redactor`; error messages never contain
  URLs/onion addresses (asserted in tests for HTTP errors).
- **Screenshot QA:** new goldens for downloads (empty, active,
  finished, Tor-off, fontScale 1.3), media dialog (light
  fontScale 1.3; dark golden re-recorded with the richer list),
  variant picker (ready light, ready dark fontScale 1.3,
  loading, failed), settings downloads section — S25 profile,
  light + dark, visually reviewed before committing.

## Library decisions (verified 2027-01-01, primary sources)

- **DocumentFile 1.1.0** — latest stable in Google Maven
  metadata; added for SAF tree access.
- **Media3 Transformer 1.11.2** — latest stable in Google Maven
  metadata, evaluated and deliberately **not** added: remuxing
  via platform `MediaExtractor`/`MediaMuxer` keeps every fetch
  on the Tor SOCKS client, with no library DataSource that could
  egress direct. FFmpegKit remains retired upstream and unused.
- GeckoView `MessageSender.session` and
  `ContentDelegate.onExternalResponse` verified from the pinned
  162 sources jar on Mozilla Maven before coding against them.

## Tests

New unit tests: HLS master/media parsing (variants, renditions,
keys/IV, byte ranges, init segment, live, DRM), DASH manifest
parsing/DRM, filename derivation/sanitization/collision, download
state machine (completed is terminal; no partial→completed jump),
progress/ETA, content-type verification, media attribution
(session wins over same-URL tabs) + dedupe/merge, and SOCKS/HTTP
against a fake Tor proxy (domain-name CONNECT for `.onion`,
chunked, Range, redirects through proxy, fail-closed, redacted
HTTP errors). The pure-logic subset (23 tests) was also compiled
and run standalone in the authoring VM; the socket tests cannot
run there (loopback TCP is intercepted in that VM) and run in CI.

## Proven vs unproven

**Proven by CI (final run below):** compiles, lint, unit tests
(incl. fake-SOCKS socket tests), screenshot verify/record, debug
APK assembly.

**Unproven until device:** real Tor SOCKS downloads (clearnet +
`.onion`), TLS through the layered socket, HLS against real
streams (AES keys, byte ranges, separate audio, TS/fMP4 remux
on the S25's extractors), SAF providers' write/rename behavior,
extension relay attribution in live Gecko, `onExternalResponse`
delivery, speed/ETA accuracy over Tor.

## Blockers / open decisions (unchanged)

- Stable signing keystore (GitHub secret + owner backup) — still
  pending; debug signing only, no secrets in repo.
- Final app icon — placeholder.
- DASH downloading — deferred, honestly labeled.
- Page-initiated one-time URL re-fetch limitation (above).
- IPtProxy GPL-3.0 / DNSTT license items in
  THIRD_PARTY_NOTICES.md still gate release beyond the owner.

## Next step

Phase 3 (scraper): saved site configs (listing template,
item-link pattern/selector, ID extraction, media rule, folder,
filename template, timeout, identity rotation every N
successes), auto-detect + manual tweak, dry-run preview,
sequential visible-tab crawl state machine with
inaccessible-item skipping and persisted resume, progress UI.

## CI outcome

Green: run
[53177832300](https://github.com/brandonmathew/makoa-browser/actions/runs/53177832300)
on commit `5ed80d9` — lint, screenshot verify against committed
goldens (35, visually reviewed at the S25 profile), unit tests
(incl. fake-SOCKS socket tests), debug APK assembly all pass.
Phase 2 commits: `bcf0759` (implementation), `bde3918` (Remuxer
csd keys — `MediaFormat` has no `KEY_CSD_*` constants), `ac4875f`
(screenshot-QA label fixes + reviewed goldens), `5ed80d9`
(re-recorded goldens + non-breaking speed unit). The two
intermediate red runs were the expected screenshot-verify gate
on new/changed goldens, reviewed before committing — not test
or lint failures. CI green proves compile/tests/screenshots
only; device behavior above remains unproven.
