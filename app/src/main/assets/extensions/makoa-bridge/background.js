"use strict";
/*
 * Makoa Bridge background script.
 *
 * Jobs:
 *  1. Observe network requests (webRequest) and report likely media
 *     (.m3u8/.mpd/.mp4/... or media MIME types) to the native app.
 *     Detections are relayed through the originating tab's content
 *     script so the native side receives the exact GeckoSession
 *     (per-tab attribution); if no content script answers (JS off,
 *     about: pages), it falls back to a direct native message and
 *     the app attributes by page URL / active tab.
 *  2. Enforce the security-level script policy (Safer: no script
 *     requests from non-HTTPS clearnet pages; Safest: none).
 *     Inline scripts cannot be blocked here — per-session
 *     allowJavascript covers direct loads; see docs/HARDENING.md.
 *  3. Accept native commands over a connectNative port, including
 *     dynamic script injection (tabs.executeScript) — the
 *     mechanism the userscript engine will build on.
 * Nothing is sent anywhere except the native app.
 */

const NATIVE_APP = "makoa";
let securityLevel = "standard";
const MEDIA_EXTENSIONS = new Set([
  "m3u8", "mpd", "mp4", "m4v", "webm", "mov", "mkv",
  "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac",
  "jpg", "jpeg", "png", "gif", "webp", "avif", "vtt", "srt",
]);

// Dedupe detections per tab so segment/playlist polling does not
// flood the native side. Cleared on top-level navigation.
const seenByTab = new Map();

function extensionOf(url) {
  try {
    const path = new URL(url).pathname.toLowerCase();
    const dot = path.lastIndexOf(".");
    return dot >= 0 ? path.slice(dot + 1) : "";
  } catch (e) {
    return "";
  }
}

function headerValue(headers, name) {
  if (!headers) return null;
  const lower = name.toLowerCase();
  for (const h of headers) {
    if (h.name && h.name.toLowerCase() === lower) return h.value || null;
  }
  return null;
}

function isLikelyMedia(url, mimeType) {
  if (mimeType) {
    const mime = mimeType.split(";")[0].trim().toLowerCase();
    if (
      mime === "application/vnd.apple.mpegurl" ||
      mime === "application/x-mpegurl" ||
      mime === "application/dash+xml" ||
      mime.startsWith("video/") ||
      mime.startsWith("audio/") ||
      mime.startsWith("image/") ||
      mime === "text/vtt"
    ) {
      return true;
    }
  }
  return MEDIA_EXTENSIONS.has(extensionOf(url));
}

function reportMedia(details, mimeType, contentLength) {
  const tabId = details.tabId;
  let seen = seenByTab.get(tabId);
  if (!seen) {
    seen = new Set();
    seenByTab.set(tabId, seen);
  }
  if (seen.has(details.url)) return;
  seen.add(details.url);

  const payload = {
    type: "media-detected",
    source: "webRequest",
    url: details.url,
    mimeType: mimeType || null,
    contentLength: contentLength || null,
    pageUrl: details.documentUrl || details.originUrl || null,
    tabId: tabId,
  };
  // Relay through the tab's content script for exact session
  // attribution; fall back to a direct native message.
  if (tabId >= 0) {
    browser.tabs.sendMessage(tabId, { type: "relay-media", payload })
      .catch(() => {
        browser.runtime.sendNativeMessage(NATIVE_APP, payload).catch(() => {});
      });
  } else {
    browser.runtime.sendNativeMessage(NATIVE_APP, payload).catch(() => {});
  }
}

browser.webRequest.onHeadersReceived.addListener(
  (details) => {
    const mimeType = headerValue(details.responseHeaders, "content-type");
    if (!isLikelyMedia(details.url, mimeType)) return;
    const length = headerValue(details.responseHeaders, "content-length");
    reportMedia(details, mimeType, length ? parseInt(length, 10) : null);
  },
  { urls: ["<all_urls>"] },
  ["responseHeaders"]
);

if (browser.webNavigation && browser.webNavigation.onCommitted) {
  browser.webNavigation.onCommitted.addListener((details) => {
    if (details.frameId === 0) seenByTab.delete(details.tabId);
  });
}
if (browser.tabs && browser.tabs.onRemoved) {
  browser.tabs.onRemoved.addListener((tabId) => {
    seenByTab.delete(tabId);
  });
}

// Content-script messages: policy requests only. Media/content
// reports go from the content script straight to native so the
// sender carries the GeckoSession.
browser.runtime.onMessage.addListener((message, sender) => {
  if (!message || typeof message.type !== "string") return;
  if (message.type === "policy-request") {
    return Promise.resolve({
      mediaTapToPlay: securityLevel !== "standard",
      level: securityLevel,
    });
  }
  // Legacy/other content messages (userscript proof) forward with
  // whatever tab context we have.
  browser.runtime.sendNativeMessage(NATIVE_APP, {
    type: message.type,
    source: "content",
    url: message.url || null,
    kindHint: message.kindHint || null,
    pageUrl: sender && sender.tab ? sender.tab.url : null,
    pageTitle: sender && sender.tab ? sender.tab.title : null,
    tabId: sender && sender.tab ? sender.tab.id : -1,
  }).catch(() => {});
});

// Native command port (app -> extension).
let nativePort = null;
try {
  nativePort = browser.runtime.connectNative(NATIVE_APP);
  nativePort.onMessage.addListener(async (message) => {
    if (!message || typeof message.type !== "string") return;
    if (message.type === "ping") {
      nativePort.postMessage({ type: "pong" });
    } else if (message.type === "security-policy") {
      securityLevel = String(message.level || "standard");
      nativePort.postMessage({ type: "security-policy-ok", level: securityLevel });
      browser.tabs.query({}).then((tabs) => {
        for (const tab of tabs) {
          browser.tabs.sendMessage(tab.id, {
            type: "security-policy",
            mediaTapToPlay: securityLevel !== "standard",
          }).catch(() => {});
        }
      }).catch(() => {});
    } else if (message.type === "collect-page") {
      // Scraper/auto-detect collection: ask the active tab's
      // content script to gather links/media (real
      // querySelectorAll). No content script (JS off, about:)
      // is an honest error, never a fabricated snapshot.
      try {
        const tabs = await browser.tabs.query({ active: true, currentWindow: true });
        if (tabs.length === 0) throw new Error("no-active-tab");
        await browser.tabs.sendMessage(tabs[0].id, {
          type: "collect-page",
          requestId: message.requestId,
          itemSelector: message.itemSelector || "",
          mediaSelector: message.mediaSelector || "",
        });
      } catch (e) {
        browser.runtime.sendNativeMessage(NATIVE_APP, {
          type: "page-snapshot-error",
          requestId: message.requestId,
          error: String(e && e.message ? e.message : e),
        }).catch(() => {});
      }
    } else if (message.type === "inject-proof") {
      try {
        const tabs = await browser.tabs.query({ active: true, currentWindow: true });
        if (tabs.length > 0) {
          await browser.tabs.executeScript(tabs[0].id, {
            code: "browser.runtime.sendMessage({type: 'userscript-proof', url: location.href});",
          });
          nativePort.postMessage({ type: "inject-proof-ok" });
        } else {
          nativePort.postMessage({ type: "inject-proof-error", error: "no-active-tab" });
        }
      } catch (e) {
        nativePort.postMessage({
          type: "inject-proof-error",
          error: String(e && e.message ? e.message : e),
        });
      }
    }
  });
} catch (e) {
  // Native messaging unavailable: reporting fails soft.
}

// --- Security-level script policy (native app is source of truth) ---

function isOnionUrl(url) {
  try {
    return new URL(url).hostname.toLowerCase().endsWith(".onion");
  } catch (e) {
    return false;
  }
}

function scriptAllowedForPage(pageUrl) {
  if (securityLevel === "standard") return true;
  if (!pageUrl || pageUrl.startsWith("about:")) return true;
  if (securityLevel === "safest") return false;
  return pageUrl.startsWith("https://") || isOnionUrl(pageUrl);
}

browser.webRequest.onBeforeRequest.addListener(
  (details) => {
    if (details.type !== "script") return {};
    const pageUrl = details.documentUrl || details.originUrl || "";
    return scriptAllowedForPage(pageUrl) ? {} : { cancel: true };
  },
  { urls: ["<all_urls>"] },
  ["blocking"]
);
