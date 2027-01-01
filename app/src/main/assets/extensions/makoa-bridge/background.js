"use strict";
/*
 * Makoa Bridge background script.
 *
 * Jobs (Phase 0 proof):
 *  1. Observe network requests (webRequest) and report likely media
 *     (.m3u8/.mpd/.mp4/... or media MIME types) to the native app.
 *  2. Forward content-script messages (media elements, proof of
 *     content-script execution) to the native app.
 *  3. Accept native commands over a connectNative port, including
 *     a dynamic script-injection proof (tabs.executeScript) — the
 *     mechanism the userscript engine will build on.
 *
 * Phase 1: also enforces the security-level script policy
 * (Safer: no script requests from non-HTTPS clearnet pages;
 * Safest: no script requests at all). Inline scripts cannot be
 * blocked here — per-session allowJavascript covers direct loads;
 * see docs/HARDENING.md. Nothing is sent anywhere except the
 * native app.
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
      mime.startsWith("image/")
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

  browser.runtime.sendNativeMessage(NATIVE_APP, {
    type: "media-detected",
    source: "webRequest",
    url: details.url,
    mimeType: mimeType || null,
    contentLength: contentLength || null,
    pageUrl: details.documentUrl || details.originUrl || null,
    tabId: tabId,
  }).catch(() => { /* native side may not be listening yet */ });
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

// Content-script messages: media elements + execution proof.
browser.runtime.onMessage.addListener((message, sender) => {
  if (!message || typeof message.type !== "string") return;
  if (message.type === "policy-request") {
    return Promise.resolve({
      mediaTapToPlay: securityLevel !== "standard",
      level: securityLevel,
    });
  }
  browser.runtime.sendNativeMessage(NATIVE_APP, {
    type: message.type,
    source: "content",
    url: message.url || null,
    kindHint: message.kindHint || null,
    pageUrl: sender && sender.tab ? sender.tab.url : null,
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
      // Push tap-to-play policy to already-open tabs.
      browser.tabs.query({}).then((tabs) => {
        for (const tab of tabs) {
          browser.tabs.sendMessage(tab.id, {
            type: "security-policy",
            mediaTapToPlay: securityLevel !== "standard",
          }).catch(() => {});
        }
      }).catch(() => {});
    } else if (message.type === "inject-proof") {
      // Dynamic injection proof: run a snippet in the active tab
      // that reports back through the content-script channel.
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
  // Native messaging unavailable: media reporting via
  // sendNativeMessage above will simply fail soft.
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
  // safer: HTTPS and .onion pages may run scripts.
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
