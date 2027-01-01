"use strict";
/*
 * Makoa Bridge content script.
 *
 * Reports media elements present in the page (video/audio/img,
 * sources, subtitle tracks, MSE blob: players) directly to the
 * native app via sendNativeMessage, so the message sender carries
 * this tab's GeckoSession for exact per-tab attribution. Also
 * relays background-script webRequest detections for the same
 * reason, and enforces media tap-to-play at Safer/Safest.
 *
 * It adds no marker elements: a bridge marker on every page
 * would be a fingerprinting gift.
 */

(function () {
  const NATIVE_APP = "makoa";
  const seen = new Set();

  function sendNative(payload) {
    try {
      browser.runtime.sendNativeMessage(NATIVE_APP, payload).catch(() => {});
    } catch (e) { /* native side may not be listening yet */ }
  }

  function report(url, kindHint) {
    if (!url) return;
    let absolute;
    try {
      absolute = new URL(url, location.href).href;
    } catch (e) {
      return;
    }
    if (seen.has(absolute)) return;
    seen.add(absolute);
    sendNative({
      type: "media-detected",
      source: kindHint === "mse-blob" ? "mse" : "content",
      url: absolute,
      kindHint: kindHint,
      pageUrl: location.href,
      pageTitle: document.title || null,
    });
  }

  function scan() {
    document.querySelectorAll("video, audio").forEach((el) => {
      const src = el.currentSrc || el.src;
      if (src && src.startsWith("blob:")) {
        // MediaSource Extensions player: the blob URL itself is
        // not downloadable; the HLS/DASH requests behind it are
        // caught by webRequest and listed separately.
        report(src, "mse-blob");
      } else {
        report(src, el.tagName.toLowerCase());
      }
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
    if (!message || typeof message.type !== "string") return;
    if (message.type === "security-policy") {
      mediaTapToPlay = !!message.mediaTapToPlay;
      enforceTapToPlay();
    } else if (message.type === "relay-media" && message.payload) {
      // Background webRequest detection for this tab: forward to
      // native from here so attribution is by session, and add
      // the page title the background script cannot see.
      const payload = Object.assign({}, message.payload, {
        pageTitle: document.title || null,
      });
      sendNative(payload);
    }
  });

  browser.runtime.sendMessage({ type: "policy-request" })
    .then((reply) => {
      if (reply && typeof reply.mediaTapToPlay === "boolean") {
        mediaTapToPlay = reply.mediaTapToPlay;
        enforceTapToPlay();
      }
    })
    .catch(() => {});

  sendNative({ type: "content-ready", url: location.href });
  scan();
  new MutationObserver(scheduleScan).observe(document.documentElement, {
    childList: true,
    subtree: true,
  });
})();
