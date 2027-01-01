# Phase 3 — built-in scraper

Date: 2027-01-01. Scope: saved site configs, auto-detect, dry
run, sequential visible-tab crawl with inaccessible skipping,
identity rotation, dedupe/resume, progress UI, JSON
import/export. CI outcome is recorded at the bottom.
**CI green proves compile/tests/screenshots only** — a real crawl
against a real onion site, extension page collection in live
Gecko, SAF folder listing, and identity rotation mid-crawl remain
device-unproven until an S25 run. Brandon receives one finished
v1 APK, not incremental builds.

## What was built

- **Site configs (Room, `makoa-scraper.db`):** named configs with
  create/edit/delete/duplicate. Listing modes: page template
  (`{page}` in path or query), next-link, item ID range, URL
  list. User-set start page/value. Item matching by `{id}` URL
  pattern, regex with capture group, and/or CSS selector; ID
  extraction from any of those. Media rule: sniffer auto-detect
  (default), CSS selector, or URL-pattern regex. Allowed media
  kinds, per-config SAF save folder (Phase 2 picker/grant reuse,
  global folder fallback), filename template default `{id}.mp4`
  with extension adjusted to actual media, HLS quality rule
  (default highest; caps at 1080/720/480, lowest), inaccessible
  timeout, identity rotation every N successful saves (default
  5, 0 = never), skip-existing, delay between items, crawl mode
  visible-tab (default) or background-fetch.
- **Auto-detect:** the bridge extension collects links from the
  current tab (real `querySelectorAll`); links are clustered by
  URL shape (`/video/<number>` → `/video/{id}`) so item links
  stand out from nav, and pagination is detected from
  `/page/<n>`, `?page=<n>`, pagination links, or rel=next/"Next".
  The proposal is shown with its evidence (cluster size, sample
  IDs, pagination description, notes) and only saved after
  review/edit in the config editor. Manual pattern/selector
  entry is always available. Visual tap-to-teach remains v2.
- **Dry run:** loads the first listing (or first IDs/URLs),
  previews matched items + IDs, marks already-saved skips, opens
  one sample item to report accessibility and detected media,
  downloads nothing. Notes call out background-fetch limits and
  no-match/no-media honestly.
- **Crawl engine:** sequential, one item at a time. Visible-tab
  mode drives the real Gecko tab; background-fetch mode uses the
  Tor-only HTTP client + HTML parsing and is labeled in UI/docs
  as server-HTML-only (JS-rendered pages will look empty there).
  Accessible = final URL routes to the expected item pattern/ID
  within the config timeout → sniff media → save via the Phase 2
  download manager (200/content verification, temp + verified
  rename, exact config filename, per-config folder, HLS quality
  rule) → success +1. Inaccessible = URL stays put / doesn't
  match after the timeout → skipped, never counts toward
  rotation. After N successes: New Identity (clear site data +
  reset tabs, then NEWNYM, wait for Tor) before the next item,
  then resume. Listing pages advance until the user stops, a
  listing has no matched items, or the mode's range/list ends.
  Pause/resume/stop (pause/stop also pause the in-flight
  download, partial kept), progress UI (page, item x/y, current
  ID, saved/skipped/inaccessible/failed, rotations, phase incl.
  Tor-off), screen kept awake while running, resume state
  persisted outside the page after every item/page (survives
  stop, restart, identity change; resume/discard offered on the
  scraper home screen).
- **Dedupe:** complete file in the save folder (SAF listing or
  app-folder listing, filename-stem match so extension changes
  still dedupe) → skipped without opening the item. Partial
  downloads are origin-keyed (`configId:itemId` download records,
  DB migration 1→2): same media URL resumes the record, a
  changed URL starts fresh rather than corrupting bytes. Filename
  collisions across configs sharing a folder dedupe by filename
  when skip-existing is on (stated in the editor); with it off,
  finalize makes the name unique (`name (1).mp4`) and the actual
  saved name is what progress/downloads report.
- **Security/privacy:** scraper forces Standard level for its
  site through a visible override (shell pill "Standard
  (scraper)" + crawl-screen note); the global level setting is
  never changed. All fetching is Tor fail-closed (Gecko proxy
  gate for visible tab, Tor SOCKS client for background fetch
  and downloads); Tor loss pauses the crawl in a Tor-off phase.
  File logs are counts/IDs only through `CrashLog` + `Redactor`
  — no URLs, onion addresses, or config contents. Configs and
  resume state are on-device only. JSON import/export is explicit
  user action via SAF; export never includes the folder grant,
  import never accepts one, imported configs are data only
  (strict parser with size/depth caps, type checks, validation;
  regex length cap + nested-quantifier/backreference rejection +
  input caps against pathological patterns).
- **UI:** scraper home (empty state, config cards with
  run/resume/dry-run/edit/duplicate/export/delete, resume
  banner, running-crawl card, Tor-off note), config editor (all
  fields with validation errors, folder picker, background-fetch
  and Standard-override notes), auto-detect review, dry-run
  preview (matched/saved/sample/notes, empty state), crawl
  progress (running/paused/Tor-off/stopped/complete/error).
  Browser menu gains Scraper; shell shows the override pill.
- **Screenshot QA:** new goldens for scraper home (list, empty,
  Tor-off, dark fontScale 1.3), editor (light, dark fontScale
  1.3, saving section), auto-detect review, dry run (ready,
  empty dark fontScale 1.3), crawl progress (running, paused,
  Tor-off, complete dark fontScale 1.3, error), shell override
  pill — S25 profile, light + dark, visually reviewed before
  committing.

## Tests

New unit tests: template expansion, ID extraction (pattern /
regex / dedupe order), filename rendering + extension adjust,
config validation, regex safety, auto-detect clustering +
pagination (path, query, next-link fallback), HTML link/media
parsing, selector subset incl. descendants, media selection,
HLS quality selection, JSON round-trip (folder grant excluded)
+ hostile input (bad scheme, pathological regex, deep nesting,
oversize) + bundle import, and the crawl state machine against
a fixture site (accessible/inaccessible/existing, rotation
after 5 successes only, resume with counts, stop persists
resume, Tor-off gate, ID-range mode, dry run saves nothing,
accessible-URL rules). The pure-logic subset was also compiled
and run standalone in the authoring VM (fixture harness, all
pass; rotation fired exactly once for 10 successes with 2
inaccessible interleaved).

## Proven vs unproven

**Proven by CI (final run below):** compiles, lint, unit tests,
screenshot verify/record, debug APK assembly.

**Unproven until device:** real onion crawl end-to-end,
extension `collect-page` collection in live Gecko (selector
fidelity, content-script presence at each security level),
inaccessible timing against a real site's routing, identity
rotation mid-crawl (tab reset + NEWNYM + resume), SAF folder
listing for dedupe across providers, background-fetch against
real HTML, screen-awake behavior, S25 density confirmation.

## Blockers / open decisions (unchanged)

- Stable signing keystore (GitHub secret + owner backup) — still
  pending; debug signing only, no secrets in repo.
- Final app icon — placeholder.
- DASH downloading — still deferred, honestly labeled; scraper
  media selection excludes DASH rather than faking a save.
- Visual tap-to-teach config picker — v2, per plan.
- IPtProxy GPL-3.0 / DNSTT license items in
  THIRD_PARTY_NOTICES.md still gate release beyond the owner.

## Next step

Phase 4 (userscripts): Tampermonkey-style metadata + GM APIs,
manager/editor/import/URL install, permission prompts for
native-power APIs, building on the bridge extension's injection
and native-messaging paths.

## CI outcome

Green 2027-01-01: run 53181416761, commit eacd7bb (51 goldens:
35 prior + 16 scraper). Failures fixed on the way: item-pattern
matching accepted /video/{id}/extra as the item (now only a
trailing slash/query/fragment may follow the ID), a wrong
relative-URL expectation in the HTML parser test, config-card
"Discard resume" clipping (action row now wraps), duplicated
"Paused — Paused" crawl subtitle, and a contradictory dry-run
empty-sample line. Unit tests, lint, screenshot verify, and
debug APK assembly all pass; device/real-site behavior remains
unproven as listed above.
