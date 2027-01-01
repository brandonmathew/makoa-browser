"use strict";
/*
 * Makoa Bridge content script.
 *
 * Reports media elements present in the page (video/audio/img and
 * their sources) to the background script, and proves content-script
 * execution on every page. It does not modify the DOM: a bridge
 * marker on every page would be a fingerprinting gift.
 */

(function () {
  function report(url, kindHint) {
    if (!url) return;
    try {
      const absolute = new URL(url, location.href).href;
      browser.runtime.sendMessage({
        type: "media-detected",
        url: absolute,
        kindHint: kindHint,
      }).catch(() => {});
    } catch (e) { /* ignore malformed URLs */ }
  }

  function scan() {
    document.querySelectorAll("video, audio").forEach((el) => {
      report(el.currentSrc || el.src, el.tagName.toLowerCase());
      el.querySelectorAll("source").forEach((s) => report(s.src, "source"));
      el.querySelectorAll("track").forEach((t) => report(t.src, "track"));
    });
    document.querySelectorAll("img").forEach((el) => {
      report(el.currentSrc || el.src, "img");
    });
  }

  let scheduled = false;
  function scheduleScan() {
    if (scheduled) return;
    scheduled = true;
    setTimeout(() => {
      scheduled = false;
      scan();
    }, 500);
  }

  browser.runtime.sendMessage({ type: "content-ready", url: location.href })
    .catch(() => {});
  scan();
  new MutationObserver(scheduleScan).observe(document.documentElement, {
    childList: true,
    subtree: true,
  });
})();
