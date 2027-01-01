"use strict";
/*
 * Makoa Bridge content script.
 *
 * Reports media elements present in the page (video/audio/img and
 * their sources) to the background script, and proves content-script
 * execution on every page. Phase 1: at Safer/Safest it also
 * enforces media tap-to-play (pause + controls, strip autoplay).
 * It adds no marker elements: a bridge marker on every page
 * would be a fingerprinting gift. The level arrives via a
 * runtime message from the background script.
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
      enforceTapToPlay();
    }, 500);
  }

  let mediaTapToPlay = false;
  function enforceTapToPlay() {
    if (!mediaTapToPlay) return;
    document.querySelectorAll("video, audio").forEach((el) => {
      el.removeAttribute("autoplay");
      el.autoplay = false;
      el.controls = true;
      if (!el.paused) el.pause();
    });
  }
  browser.runtime.onMessage.addListener((message) => {
    if (message && message.type === "security-policy") {
      mediaTapToPlay = !!message.mediaTapToPlay;
      enforceTapToPlay();
    }
  });
  // Ask background for the current policy on load.
  browser.runtime.sendMessage({ type: "policy-request" })
    .then((reply) => {
      if (reply && typeof reply.mediaTapToPlay === "boolean") {
        mediaTapToPlay = reply.mediaTapToPlay;
        enforceTapToPlay();
      }
    })
    .catch(() => {});

  browser.runtime.sendMessage({ type: "content-ready", url: location.href })
    .catch(() => {});
  scan();
  new MutationObserver(scheduleScan).observe(document.documentElement, {
    childList: true,
    subtree: true,
  });
})();
