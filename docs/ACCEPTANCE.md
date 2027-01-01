# S25 acceptance checklist (Brandon)

Run once on the Galaxy S25 (default resolution/font/display)
with the finished v1 APK. Check each item; note anything that
looks wrong, clips, overlaps, or behaves differently. This is
the first device run — CI proved compile/tests/screenshots
only, so failures here are expected possibilities, not
surprises. Do not use the browser for anything sensitive until
the leak checks pass.

## Install + first launch

- [ ] APK installs (sideload) without signature conflict.
- [ ] App opens to Tor connecting with bootstrap %; nothing
      loads before "Tor connected".
- [ ] Settings → Diagnostics: proxy prefs verified = yes,
      bridge extension installed, versions shown.
- [ ] Address bar search (DuckDuckGo) works over Tor; no
      suggestions while typing.

## Browsing

- [ ] Clearnet HTTPS site loads; lock icon correct.
- [ ] A `.onion` site loads.
- [ ] Leak check page (e.g. check.torproject.org) shows Tor
      exit; DNS/WebRTC leak test shows no real IP/DNS.
- [ ] Tabs: open/switch/close, tab tray titles, new tab.
- [ ] Bookmark add/open/delete; bookmark survives app restart;
      tabs/history do not.
- [ ] Find in page, desktop-site toggle, share/copy link.
- [ ] Security levels: Safer blocks JS on HTTP clearnet;
      Safest blocks JS everywhere; Standard restores. Pill
      shows the level.
- [ ] New identity: tabs/cookies cleared, fresh circuits,
      browsing resumes.
- [ ] Kill Tor (airplane mode): pages/downloads block, nothing
      goes direct; recovery when network returns.
- [ ] Bridges (optional): paste obfs4 bridge lines, save,
      Tor reconnects through them; remove and reconnect plain.

## Media + downloads

- [ ] Video page shows media badge with count; list shows
      stream/file entries.
- [ ] Direct file download completes to chosen folder; file
      opens/plays.
- [ ] HLS download: variant picker, progress/speed/ETA,
      pause/resume, finished MP4 plays with audio.
- [ ] Download while Tor drops: pauses, never continues
      direct; resume works.
- [ ] Partial file is never shown as complete.

## Userscripts

- [ ] Create script in editor (keyboard usable, highlighting,
      find/replace), save, runs on matched site.
- [ ] Import a `.user.js`; install one from URL over Tor with
      review screen; grants/permissions prompt as expected.
- [ ] GM storage persists per script; console shows output;
      menu command appears in browser menu.
- [ ] Script site at Safest shows "Standard (script)" pill.

## Scraper

- [ ] Auto-detect on a listing page proposes item pattern +
      pagination; review/edit/save config.
- [ ] Dry run lists matched IDs + already-saved, downloads
      nothing.
- [ ] Real run: sequential visible tab, accessible items save
      as `{id}.mp4`, inaccessible items skip after timeout.
- [ ] After 5 successful saves, identity rotates and crawl
      resumes; pause/resume/stop work; resume state survives
      app restart.
- [ ] Re-run skips complete files, retries partials.

## UI + crash handling

- [ ] Light and dark theme pass: every screen readable, no
      clipping/overlap at default font/display.
- [ ] Large font (system font size up): no clipped buttons.
- [ ] Diagnostics copy/share log contains no URLs/onions.
- [ ] Force-stop/relaunch: no history, bookmarks/scripts/
      configs intact.

## Report back

Anything unchecked or wrong, with the screen and what happened.
Crash logs live in `Android/data/com.makoa.browser/files/`
(redacted) — share `crashlog.txt` if it crashes.
