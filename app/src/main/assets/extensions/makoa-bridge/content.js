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
  // The background script may inject this file manually into a
  // page that predates the extension (collect-page retry).
  // Guard against double registration in the same page.
  if (globalThis.__makoaBridgeContentLoaded) return;
  globalThis.__makoaBridgeContentLoaded = true;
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
    } else if (message.type === "collect-page") {
      collectPage(message);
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

  // Scraper/auto-detect collection. Selectors run through the
  // page's real querySelectorAll; an invalid selector falls back
  // to all anchors rather than failing the crawl. Caps keep a
  // hostile/huge page from flooding native messaging.
  function collectPage(message) {
    const MAX_LINKS = 2000;
    let anchors;
    try {
      anchors = message.itemSelector
        ? document.querySelectorAll(message.itemSelector)
        : document.querySelectorAll("a[href]");
    } catch (e) {
      anchors = document.querySelectorAll("a[href]");
    }
    const links = [];
    anchors.forEach((el) => {
      if (links.length >= MAX_LINKS) return;
      const href = el.href || el.getAttribute("href");
      if (!href) return;
      let absolute;
      try {
        absolute = new URL(href, location.href).href;
      } catch (e) {
        return;
      }
      links.push({
        url: absolute,
        text: (el.textContent || "").replace(/\s+/g, " ").trim().slice(0, 200),
        rel: el.getAttribute("rel") || "",
        className: typeof el.className === "string" ? el.className : "",
        elementId: el.id || "",
      });
    });
    const mediaUrls = [];
    const selectorMediaUrls = [];
    const pushTo = (list, value) => {
      if (!value || list.length >= 500) return;
      try {
        const absolute = new URL(value, location.href).href;
        if (!list.includes(absolute)) list.push(absolute);
      } catch (e) { /* ignore */ }
    };
    const pushMedia = (value) => pushTo(mediaUrls, value);
    if (message.mediaSelector) {
      try {
        document.querySelectorAll(message.mediaSelector).forEach((el) => {
          pushTo(selectorMediaUrls, el.currentSrc || el.src || el.href ||
            el.getAttribute("data-src"));
        });
      } catch (e) { /* invalid selector: no selector media */ }
    }
    document.querySelectorAll("video, audio, img, source, track")
      .forEach((el) => pushMedia(el.currentSrc || el.src));
    sendNative({
      type: "page-snapshot",
      requestId: message.requestId,
      url: location.href,
      title: document.title || "",
      links: links,
      mediaUrls: mediaUrls,
      selectorMediaUrls: selectorMediaUrls,
    });
  }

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
