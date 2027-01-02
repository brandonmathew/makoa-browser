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
let standardOverrideRegexes = [];
let scraperOverride = false;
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

// Listener registration is guarded: an unguarded throw here
// would kill background evaluation before connectNative below,
// silently taking down media detection AND native commands.
function reportExtensionError(context, error) {
  try {
    browser.runtime.sendNativeMessage(NATIVE_APP, {
      type: "extension-error",
      message: context + ": " +
        String(error && error.message ? error.message : error),
    }).catch(() => {});
  } catch (e) { /* native side unreachable */ }
}

// Capture the Cookie header the page's own media request
// carried, so a user-specified download can present the same
// session (hotlink/cookie-gated CDNs 403 otherwise). Sent
// directly to native, never relayed through the content
// script, never stored by the extension beyond this map.
const cookieByUrl = new Map();
try {
  browser.webRequest.onBeforeSendHeaders.addListener(
    (details) => {
      if (!isLikelyMedia(details.url, null)) return;
      const cookie = headerValue(details.requestHeaders, "cookie");
      if (!cookie) return;
      if (cookieByUrl.size > 200) cookieByUrl.clear();
      cookieByUrl.set(details.url, cookie);
      browser.runtime.sendNativeMessage(NATIVE_APP, {
        type: "media-headers",
        url: details.url,
        cookie: cookie,
      }).catch(() => {});
    },
    { urls: ["<all_urls>"] },
    ["requestHeaders"]
  );
} catch (e) {
  reportExtensionError("webRequest.onBeforeSendHeaders registration", e);
}

try {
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
} catch (e) {
  reportExtensionError("webRequest.onHeadersReceived registration", e);
}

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
    const pageUrl = sender && sender.tab ? sender.tab.url : "";
    return Promise.resolve({
      mediaTapToPlay: securityLevel !== "standard" &&
        !scraperOverride && !isStandardOverridePage(pageUrl),
      level: securityLevel,
    });
  }
  if (message.type === "gm-call" || message.type === "gm-abort") {
    handleGmMessage(message, sender);
    return;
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

/*
 * Finds the tab native commands should act on. Primary: the
 * extension registry's active tab (the app now calls
 * webExtensionController.setTabActive; v1.0.0 never did, so
 * this query returned empty on device — "no-active-tab").
 * Fallback, belt-and-braces: all tabs, matched against the
 * native-known active URL, else the first http(s) tab.
 */
async function findTargetTab(activeUrl) {
  const active = await browser.tabs.query({
    active: true, currentWindow: true,
  }).catch(() => []);
  const all = await browser.tabs.query({}).catch(() => []);
  const webTabs = all.filter((tab) => isInjectableUrl(tab.url));
  // Exact URL match first: after tab reset/identity rotation
  // the active tab can be about:blank, and executeScript on
  // it fails "Missing host permission for the tab" (device
  // log 21:57). Never target a non-injectable tab.
  if (activeUrl && isInjectableUrl(activeUrl)) {
    const match = webTabs.find((tab) => tab.url === activeUrl);
    if (match) return match;
  }
  if (active.length > 0 && isInjectableUrl(active[0].url)) {
    return active[0];
  }
  if (webTabs.length > 0) return webTabs[0];
  throw new Error("tab-not-loaded-yet");
}

// Every await in a native-command handler is bounded: a
// promise that never settles must become an honest error reply,
// never silence (v1.0.1 collect-page timed out natively with no
// page-snapshot-error because an await below never settled).
function withTimeout(promise, ms, label) {
  return Promise.race([
    promise,
    new Promise((_, reject) => setTimeout(
      () => reject(new Error(label + "-timeout")), ms)),
  ]);
}

// Self-contained page collector, run via tabs.executeScript so
// collection does not depend on the declarative content script
// or on content-script native messaging reaching the app.
// Returns the snapshot object as the executeScript result.
function makoaCollectPage(itemSelector, mediaSelector) {
  const MAX_LINKS = 2000;
  let anchors;
  try {
    anchors = itemSelector
      ? document.querySelectorAll(itemSelector)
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
  if (mediaSelector) {
    try {
      document.querySelectorAll(mediaSelector).forEach((el) => {
        pushTo(selectorMediaUrls, el.currentSrc || el.src || el.href ||
          el.getAttribute("data-src"));
      });
    } catch (e) { /* invalid selector: no selector media */ }
  }
  document.querySelectorAll("video, audio, img, source, track")
    .forEach((el) => pushTo(mediaUrls, el.currentSrc || el.src));
  return {
    url: location.href,
    title: document.title || "",
    links: links,
    mediaUrls: mediaUrls,
    selectorMediaUrls: selectorMediaUrls,
  };
}

async function collectFromTab(tab, message) {
  const itemSelector = message.itemSelector || "";
  const mediaSelector = message.mediaSelector || "";
  // Primary: executeScript collector, result returned directly
  // to the background, which replies over background native
  // messaging (proven working on device).
  try {
    const results = await withTimeout(
      browser.tabs.executeScript(tab.id, {
        runAt: "document_idle",
        code: "(" + makoaCollectPage.toString() + ")(" +
          JSON.stringify(itemSelector) + "," +
          JSON.stringify(mediaSelector) + ");",
      }), 8000, "executeScript-collect");
    const snapshot = Array.isArray(results) ? results[0] : null;
    if (snapshot && Array.isArray(snapshot.links)) {
      return Object.assign({}, snapshot, { collectPath: "executeScript" });
    }
    throw new Error("executeScript-collect-empty");
  } catch (execError) {
    // Fallback: declarative content script. It replies via
    // sendNativeMessage from the content context, which the
    // app now receives via the session-level delegate. Bounded
    // here only for the send; native side has its own timeout
    // and the error below is sent if the send itself fails.
    try {
      await withTimeout(
        browser.tabs.sendMessage(tab.id, {
          type: "collect-page",
          requestId: message.requestId,
          itemSelector: itemSelector,
          mediaSelector: mediaSelector,
        }), 5000, "content-collect");
      return null; // content script replies directly to native
    } catch (sendError) {
      throw new Error(
        String(execError && execError.message ? execError.message : execError) +
        "; content: " +
        String(sendError && sendError.message ? sendError.message : sendError));
    }
  }
}

// Native command port (app -> extension), with reconnect: a
// disconnect (seen once in Brandon's v1.0.1 log) must not
// silently kill native commands for the rest of the session.
let nativePort = null;
let nativeReconnectMs = 1000;
function postNative(message) {
  if (!nativePort) return;
  try { nativePort.postMessage(message); } catch (e) { /* reconnect pending */ }
}
function connectNativePort() {
  try {
    nativePort = browser.runtime.connectNative(NATIVE_APP);
  } catch (e) {
    nativePort = null;
    setTimeout(connectNativePort, nativeReconnectMs);
    return;
  }
  nativeReconnectMs = 1000;
  nativePort.onDisconnect.addListener(() => {
    nativePort = null;
    setTimeout(connectNativePort, nativeReconnectMs);
    nativeReconnectMs = Math.min(nativeReconnectMs * 2, 30000);
  });
  nativePort.onMessage.addListener(handleNativeMessage);
  try {
    postNative({ type: "hello", version: "0.5.4" });
  } catch (e) { /* onDisconnect will reconnect */ }
}
setInterval(() => {
  if (nativePort) {
    try {
      postNative({ type: "heartbeat" });
    } catch (e) { /* onDisconnect will reconnect */ }
  }
}, 30000);
async function handleNativeMessage(message) {
    if (!message || typeof message.type !== "string") return;
    if (message.type === "ping") {
      postNative({ type: "pong" });
    } else if (message.type === "userscripts-sync") {
      userScripts = Array.isArray(message.scripts) ? message.scripts : [];
      pruneInjections();
      injectIntoExistingTabs();
    } else if (message.type === "gm-result" ||
        message.type === "gm-progress") {
      forwardGmResult(message);
    } else if (message.type === "menu-invoke") {
      forwardMenuInvoke(message);
    } else if (message.type === "security-policy") {
      securityLevel = String(message.level || "standard");
      standardOverrideRegexes =
        Array.isArray(message.standardOverrideRegexes)
          ? message.standardOverrideRegexes : [];
      scraperOverride = !!message.scraperOverride;
      postNative({ type: "security-policy-ok", level: securityLevel });
      browser.tabs.query({}).then((tabs) => {
        for (const tab of tabs) {
          browser.tabs.sendMessage(tab.id, {
            type: "security-policy",
            mediaTapToPlay: securityLevel !== "standard" &&
              !scraperOverride && !isStandardOverridePage(tab.url),
          }).catch(() => {});
        }
      }).catch(() => {});
    } else if (message.type === "collect-page") {
      // Always reply: page-snapshot or page-snapshot-error,
      // bounded. Silence is a bug (v1.0.1 timeout).
      try {
        const tab = await withTimeout(
          findTargetTab(message.activeUrl), 5000, "find-tab");
        const snapshot = await collectFromTab(tab, message);
        if (snapshot) {
          await browser.runtime.sendNativeMessage(NATIVE_APP,
            Object.assign({
              type: "page-snapshot",
              requestId: message.requestId,
            }, snapshot)).catch(() => {});
        }
        // snapshot === null: content-script fallback replied
        // directly to native with the same requestId.
      } catch (e) {
        browser.runtime.sendNativeMessage(NATIVE_APP, {
          type: "page-snapshot-error",
          requestId: message.requestId,
          error: String(e && e.message ? e.message : e),
        }).catch(() => {});
      }
    } else if (message.type === "inject-proof") {
      try {
        const tab = await withTimeout(
          findTargetTab(message.activeUrl), 5000, "find-tab");
        await withTimeout(browser.tabs.executeScript(tab.id, {
          code: "browser.runtime.sendMessage({type: 'userscript-proof', url: location.href});",
        }), 8000, "executeScript-proof");
        postNative({ type: "inject-proof-ok" });
      } catch (e) {
        postNative({
          type: "inject-proof-error",
          error: String(e && e.message ? e.message : e),
        });
      }
    }
}
connectNativePort();

// --- Security-level script policy (native app is source of truth) ---

function isOnionUrl(url) {
  try {
    return new URL(url).hostname.toLowerCase().endsWith(".onion");
  } catch (e) {
    return false;
  }
}

function isStandardOverridePage(pageUrl) {
  if (!pageUrl) return false;
  for (const pattern of standardOverrideRegexes) {
    try {
      if (new RegExp(pattern).test(pageUrl)) return true;
    } catch (e) { /* bad regex from native: ignore */ }
  }
  return userScripts.some((script) => scriptMatchesUrl(script, pageUrl));
}

function scriptAllowedForPage(pageUrl) {
  if (securityLevel === "standard") return true;
  if (!pageUrl || pageUrl.startsWith("about:")) return true;
  // Userscript/scraper sites require Standard, visibly in the
  // shell; the global level itself is never changed.
  if (scraperOverride || isStandardOverridePage(pageUrl)) return true;
  if (securityLevel === "safest") return false;
  return pageUrl.startsWith("https://") || isOnionUrl(pageUrl);
}

try {
  browser.webRequest.onBeforeRequest.addListener(
    (details) => {
      if (details.type !== "script") return {};
      const pageUrl = details.documentUrl || details.originUrl || "";
      return scriptAllowedForPage(pageUrl) ? {} : { cancel: true };
    },
    { urls: ["<all_urls>"] },
    ["blocking"]
  );
} catch (e) {
  reportExtensionError("webRequest.onBeforeRequest registration", e);
}

// --- Userscripts ---------------------------------------------------
//
// Authentication boundary (see docs/PHASE4.md):
//  - Each injection gets a random 128-bit token, held only in the
//    wrapper closure inside the isolated content-script world.
//    Page JS cannot see the wrapper or the token.
//  - GM calls arrive here via runtime messages; this background
//    script validates (sender tab + frame + script + token)
//    against the injection registry before forwarding to native
//    over the native port, asserting script identity itself.
//    A payload claiming another scriptId is ignored/rejected.
//  - Native accepts GM calls only on this port, never via
//    sendNativeMessage from a content script, and re-checks
//    grants/permissions/connect rules.
// Residual: content scripts of one extension share an isolated
// global in Gecko, so a malicious *userscript* (user-installed,
// trusted code) could try to interfere with another script's
// wrapper. Tokens are never globals and responses are
// token-checked, but scripts are not sandboxed from each other
// the way they are from the page. Documented, not hidden.

let userScripts = [];
// key: tabId:frameId:scriptId -> {token, url, runAts:Set}
const injections = new Map();
// callId -> {tabId, frameId, scriptId, token}
const pendingGmCalls = new Map();

function randomToken() {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function isInjectableUrl(url) {
  return typeof url === "string" &&
    (url.startsWith("http://") || url.startsWith("https://"));
}

function globToRegExp(glob) {
  let out = "^";
  for (const ch of glob) {
    if (ch === "*") out += ".*";
    else if (ch === "?") out += ".";
    else out += ch.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  }
  return new RegExp(out + "$");
}

function matchPatternMatches(pattern, url) {
  if (pattern === "<all_urls>") return isInjectableUrl(url);
  const sep = pattern.indexOf("://");
  if (sep <= 0) return false;
  const scheme = pattern.slice(0, sep).toLowerCase();
  const rest = pattern.slice(sep + 3);
  const slash = rest.indexOf("/");
  if (slash < 0) return false;
  let host = rest.slice(0, slash).toLowerCase();
  const pathGlob = rest.slice(slash);
  const portColon = host.lastIndexOf(":");
  if (portColon > 0 && /^\d+$/.test(host.slice(portColon + 1))) {
    host = host.slice(0, portColon);
  }
  let parsed;
  try {
    parsed = new URL(url);
  } catch (e) {
    return false;
  }
  const urlScheme = parsed.protocol.replace(":", "").toLowerCase();
  if (urlScheme !== "http" && urlScheme !== "https") return false;
  if (scheme !== "*" && scheme !== urlScheme) return false;
  const urlHost = parsed.hostname.toLowerCase();
  let hostOk;
  if (host === "*") hostOk = true;
  else if (host.startsWith("*.")) {
    const base = host.slice(2);
    hostOk = urlHost === base || urlHost.endsWith("." + base);
  } else hostOk = host === urlHost;
  if (!hostOk) return false;
  const path = (parsed.pathname || "/") + parsed.search;
  return globToRegExp(pathGlob).test(path);
}

function includeGlobMatches(pattern, url) {
  const trimmed = String(pattern).trim();
  if (trimmed.length > 2 && trimmed.startsWith("/") &&
      trimmed.endsWith("/")) {
    try {
      return new RegExp(trimmed.slice(1, -1)).test(url);
    } catch (e) {
      return false;
    }
  }
  if (!trimmed.includes("*")) {
    return url === trimmed || url.startsWith(trimmed);
  }
  return globToRegExp(trimmed).test(url);
}

function scriptMatchesUrl(script, url) {
  if (!isInjectableUrl(url)) return false;
  if ((script.excludeMatches || []).some(
      (p) => matchPatternMatches(p, url))) return false;
  if ((script.excludes || []).some(
      (p) => includeGlobMatches(p, url))) return false;
  if ((script.matches || []).some(
      (p) => matchPatternMatches(p, url))) return true;
  return (script.includes || []).some(
    (p) => includeGlobMatches(p, url));
}

function injectionKey(tabId, frameId, scriptId) {
  return tabId + ":" + frameId + ":" + scriptId;
}

function pruneInjections() {
  const live = new Set(userScripts.map((s) => s.id));
  for (const [key, entry] of injections) {
    const scriptId = Number(key.split(":")[2]);
    if (!live.has(scriptId)) injections.delete(key);
  }
}

async function injectScript(tabId, frameId, url, script, runAt) {
  if (!scriptMatchesUrl(script, url)) return;
  if (script.noFrames && frameId !== 0) return;
  const key = injectionKey(tabId, frameId, script.id);
  let entry = injections.get(key);
  if (entry && entry.url === url && entry.runAts.has(runAt)) return;
  if (!entry || entry.url !== url) {
    entry = { token: randomToken(), url, runAts: new Set() };
    injections.set(key, entry);
  }
  entry.runAts.add(runAt);
  const runAtOption = runAt === "document-start"
    ? "document_start"
    : runAt === "document-end" ? "document_end" : "document_idle";
  try {
    if (script.grantNone) {
      // @grant none: true page-realm injection, no GM APIs.
      const pageCode = (script.requires || [])
        .map((r) => r.body).join("\n;\n") +
        "\n;\n" + script.source;
      await browser.tabs.executeScript(tabId, {
        frameId,
        runAt: runAtOption,
        code: "(() => { const s = document.createElement('script');" +
          "s.textContent = " + JSON.stringify(pageCode) + ";" +
          "(document.head || document.documentElement)" +
          ".appendChild(s); s.remove(); })();",
      });
    } else {
      const bundle = Object.assign({}, script, {
        token: entry.token,
      });
      await browser.tabs.executeScript(tabId, {
        frameId,
        runAt: runAtOption,
        code: "(" + makoaUserscriptWrapper.toString() + ")(" +
          JSON.stringify(bundle) + ");",
      });
    }
  } catch (e) {
    entry.runAts.delete(runAt);
    browser.runtime.sendNativeMessage(NATIVE_APP, {
      type: "userscript-error",
      scriptId: script.id,
      message: "Injection failed: " +
        String(e && e.message ? e.message : e),
    }).catch(() => {});
  }
}

function injectForEvent(tabId, frameId, url, runAts) {
  if (!isInjectableUrl(url)) return;
  for (const script of userScripts) {
    if (runAts.includes(script.runAt)) {
      injectScript(tabId, frameId, url, script, script.runAt);
    }
  }
}

function injectIntoExistingTabs() {
  browser.tabs.query({}).then((tabs) => {
    for (const tab of tabs) {
      if (tab.id >= 0 && isInjectableUrl(tab.url)) {
        // Already-loaded pages: start/end scripts run late,
        // at idle. Honest approximation, documented.
        injectForEvent(tab.id, 0, tab.url,
          ["document-start", "document-end", "document-idle"]);
      }
    }
  }).catch(() => {});
}

if (browser.webNavigation) {
  browser.webNavigation.onCommitted.addListener((details) => {
    if (details.frameId === 0) {
      // New top-level navigation: old tokens die with the page.
      for (const key of Array.from(injections.keys())) {
        if (key.startsWith(details.tabId + ":")) {
          injections.delete(key);
        }
      }
      seenByTab.delete(details.tabId);
    }
    injectForEvent(details.tabId, details.frameId, details.url,
      ["document-start"]);
  });
  browser.webNavigation.onDOMContentLoaded.addListener((details) => {
    injectForEvent(details.tabId, details.frameId, details.url,
      ["document-start", "document-end"]);
  });
  browser.webNavigation.onCompleted.addListener((details) => {
    injectForEvent(details.tabId, details.frameId, details.url,
      ["document-start", "document-end", "document-idle"]);
  });
  if (browser.webNavigation.onHistoryStateUpdated) {
    browser.webNavigation.onHistoryStateUpdated.addListener(
      (details) => {
        // SPA navigation: inject scripts matching the new URL
        // that have not run for it. Run-at timing collapses to
        // "now" for SPA route changes.
        injectForEvent(details.tabId, details.frameId, details.url,
          ["document-start", "document-end", "document-idle"]);
      });
  }
}
if (browser.tabs && browser.tabs.onRemoved) {
  browser.tabs.onRemoved.addListener((tabId) => {
    for (const key of Array.from(injections.keys())) {
      if (key.startsWith(tabId + ":")) injections.delete(key);
    }
  });
}

// --- GM broker ---

function handleGmMessage(message, sender) {
  const tabId = sender && sender.tab ? sender.tab.id : -1;
  const frameId = sender && typeof sender.frameId === "number"
    ? sender.frameId : 0;
  if (tabId < 0 || !nativePort) return;
  const scriptId = Number(message.scriptId);
  const entry = injections.get(injectionKey(tabId, frameId, scriptId)) ||
    injections.get(injectionKey(tabId, 0, scriptId));
  // Identity comes from the registry + token, never the payload.
  if (!entry || entry.token !== message.token) return;
  if (message.type === "gm-abort") {
    pendingGmCalls.delete(message.callId);
    postNative({
      type: "gm-abort",
      callId: message.callId,
      scriptId,
      tabId,
    });
    return;
  }
  pendingGmCalls.set(message.callId, {
    tabId, frameId, scriptId, token: entry.token,
  });
  postNative({
    type: "gm-call",
    callId: message.callId,
    scriptId,
    tabId,
    frameId,
    pageUrl: sender.tab.url || entry.url,
    method: message.method,
    args: message.args || {},
  });
}

function forwardGmResult(message) {
  const pending = pendingGmCalls.get(message.callId);
  if (!pending) return;
  if (message.type === "gm-result") {
    pendingGmCalls.delete(message.callId);
  }
  browser.tabs.sendMessage(pending.tabId, {
    type: message.type,
    token: pending.token,
    callId: message.callId,
    ok: message.ok,
    value: message.value,
    error: message.error,
    loaded: message.loaded,
    total: message.total,
  }, { frameId: pending.frameId }).catch(() => {});
}

function forwardMenuInvoke(message) {
  // Prefer the top frame's injection for this script/tab.
  let entry = injections.get(
    injectionKey(message.tabId, 0, message.scriptId));
  let frameId = 0;
  if (!entry) {
    for (const [key, value] of injections) {
      const parts = key.split(":");
      if (Number(parts[0]) === message.tabId &&
          Number(parts[2]) === message.scriptId) {
        entry = value;
        frameId = Number(parts[1]);
        break;
      }
    }
  }
  if (!entry) return;
  browser.tabs.sendMessage(message.tabId, {
    type: "menu-invoke",
    token: entry.token,
    commandId: message.commandId,
  }, { frameId }).catch(() => {});
}

// --- Wrapper runtime (serialized into the content-script world) ---
//
// Runs in the extension's isolated world: DOM is shared with the
// page, JS globals are not. unsafeWindow is the page window
// (wrappedJSObject). Script code is evaluated with GM APIs,
// console, window/document/location as scope parameters, so
// script globals do not leak to the page and page globals do not
// leak in except through unsafeWindow. This is close to
// Tampermonkey semantics but not the page realm; @grant none
// scripts get true page-realm injection instead (above).
function makoaUserscriptWrapper(bundle) {
  const token = bundle.token;
  const scriptId = bundle.id;
  const sendMessage =
    browser.runtime.sendMessage.bind(browser.runtime);
  const addMessageListener =
    browser.runtime.onMessage.addListener.bind(browser.runtime.onMessage);
  const pending = new Map();
  const menuCallbacks = new Map();
  const valueListeners = new Map();
  let callCounter = 0;
  const storage = Object.assign({}, bundle.storage || {});
  const resources = {};
  for (const resource of bundle.resources || []) {
    resources[resource.name] = resource.body;
  }

  function nextCallId() {
    callCounter += 1;
    return scriptId + "-" + Date.now() + "-" + callCounter + "-" +
      Math.random().toString(36).slice(2);
  }

  function gmCall(method, args, callbacks, presetCallId) {
    const callId = presetCallId || nextCallId();
    return new Promise((resolve, reject) => {
      pending.set(callId, { resolve, reject, callbacks });
      sendMessage({
        type: "gm-call",
        scriptId,
        token,
        callId,
        method,
        args: args || {},
      }).catch((e) => {
        pending.delete(callId);
        reject(e);
      });
    }).then((value) => {
      if (callbacks && callbacks.onload) callbacks.onload(value);
      return value;
    }, (error) => {
      if (callbacks && callbacks.onerror) callbacks.onerror(error);
      throw error;
    });
  }

  function gmAbort(callId) {
    sendMessage({
      type: "gm-abort", scriptId, token, callId,
    }).catch(() => {});
    const entry = pending.get(callId);
    if (entry) {
      pending.delete(callId);
      const error = new Error("aborted");
      error.name = "AbortError";
      if (entry.callbacks && entry.callbacks.onabort) {
        entry.callbacks.onabort(error);
      }
      entry.reject(error);
    }
  }

  addMessageListener((message) => {
    if (!message || message.token !== token) return;
    if (message.type === "menu-invoke") {
      const callback = menuCallbacks.get(message.commandId);
      if (callback) {
        try {
          callback();
        } catch (e) {
          reportError(e);
        }
      }
      return;
    }
    const entry = pending.get(message.callId);
    if (!entry) return;
    if (message.type === "gm-progress") {
      if (entry.callbacks && entry.callbacks.onprogress) {
        entry.callbacks.onprogress({
          loaded: message.loaded,
          total: message.total,
          lengthComputable: message.total > 0,
        });
      }
      return;
    }
    if (message.type !== "gm-result") return;
    pending.delete(message.callId);
    if (message.ok) entry.resolve(message.value);
    else entry.reject(new Error(message.error || "GM call failed"));
  });

  const pageWindow = window.wrappedJSObject || window;
  const realConsole = console;

  function formatArgs(args) {
    return args.map((arg) => {
      if (typeof arg === "string") return arg;
      try {
        return JSON.stringify(arg);
      } catch (e) {
        return String(arg);
      }
    }).join(" ");
  }

  function logToNative(level, args) {
    gmCall("console", { level, message: formatArgs(args) })
      .catch(() => {});
  }

  const scriptConsole = {
    log: (...args) => {
      realConsole.log(...args);
      logToNative("log", args);
    },
    info: (...args) => {
      realConsole.info(...args);
      logToNative("info", args);
    },
    warn: (...args) => {
      realConsole.warn(...args);
      logToNative("warn", args);
    },
    error: (...args) => {
      realConsole.error(...args);
      logToNative("error", args);
    },
    debug: (...args) => {
      realConsole.debug(...args);
      logToNative("debug", args);
    },
  };

  function reportError(error) {
    const message = error && error.stack
      ? String(error.stack)
      : String(error);
    scriptConsole.error("[" + bundle.name + "] " + message);
  }

  function notifyValueListeners(key, oldValue, newValue, remote) {
    const listeners = valueListeners.get(key) || [];
    for (const listener of listeners) {
      try {
        listener(key, oldValue, newValue, remote);
      } catch (e) {
        reportError(e);
      }
    }
  }

  function GM_setValue(key, value) {
    const oldValue = storage[key];
    storage[key] = value;
    notifyValueListeners(key, oldValue, value, false);
    return gmCall("setValue", { key: String(key), value });
  }
  function GM_getValue(key, defaultValue) {
    return Object.prototype.hasOwnProperty.call(storage, key)
      ? storage[key] : defaultValue;
  }
  function GM_deleteValue(key) {
    const oldValue = storage[key];
    delete storage[key];
    notifyValueListeners(key, oldValue, undefined, false);
    return gmCall("deleteValue", { key: String(key) });
  }
  function GM_listValues() {
    return Object.keys(storage);
  }
  function GM_addValueChangeListener(key, listener) {
    const list = valueListeners.get(key) || [];
    list.push(listener);
    valueListeners.set(key, list);
    return listener;
  }
  function GM_removeValueChangeListener(listener) {
    for (const [key, list] of valueListeners) {
      valueListeners.set(
        key, list.filter((entry) => entry !== listener));
    }
  }

  function base64ToBytes(base64) {
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
      bytes[i] = binary.charCodeAt(i);
    }
    return bytes;
  }
  function bytesToBase64(bytes) {
    let binary = "";
    const chunk = 0x8000;
    for (let i = 0; i < bytes.length; i += chunk) {
      binary += String.fromCharCode.apply(
        null, bytes.subarray(i, i + chunk));
    }
    return btoa(binary);
  }

  function GM_xmlhttpRequest(details) {
    const callIdHolder = { callId: null };
    const callbacks = {
      onprogress: details.onprogress,
      onabort: details.onabort,
    };
    const promise = (async () => {
      const args = {
        method: (details.method || "GET").toUpperCase(),
        url: new URL(details.url, location.href).href,
        headers: details.headers || {},
        timeout: details.timeout || 0,
        responseType: details.responseType || "",
        overrideMimeType: details.overrideMimeType || "",
      };
      const data = details.data;
      if (data != null) {
        if (typeof data === "string") {
          args.data = data;
        } else if (data instanceof URLSearchParams) {
          args.data = data.toString();
        } else if (data instanceof ArrayBuffer) {
          args.dataBase64 = bytesToBase64(new Uint8Array(data));
        } else if (ArrayBuffer.isView(data)) {
          args.dataBase64 = bytesToBase64(
            new Uint8Array(data.buffer, data.byteOffset,
              data.byteLength));
        } else if (typeof Blob !== "undefined" &&
            data instanceof Blob) {
          args.dataBase64 = bytesToBase64(
            new Uint8Array(await data.arrayBuffer()));
        } else if (typeof FormData !== "undefined" &&
            data instanceof FormData) {
          throw new Error(
            "GM_xmlhttpRequest FormData bodies are not supported " +
            "in Makoa yet; send URLSearchParams or a string");
        } else {
          args.data = String(data);
        }
      }
      callIdHolder.callId = nextCallId();
      const result = await gmCall(
        "xmlhttpRequest", args, callbacks, callIdHolder.callId)
        .catch((error) => {
          if (error && error.message === "timeout" &&
              details.ontimeout) {
            details.ontimeout(error);
          }
          throw error;
        });
      const response = {
        status: result.status,
        statusText: result.statusText,
        responseHeaders: result.responseHeaders,
        finalUrl: result.finalUrl,
        readyState: 4,
        responseText: result.responseText || "",
        response: null,
      };
      const type = details.responseType || "";
      if (type === "json") {
        try {
          response.response = JSON.parse(response.responseText);
        } catch (e) {
          response.response = null;
        }
      } else if (type === "arraybuffer") {
        response.response =
          base64ToBytes(result.responseBase64 || "").buffer;
      } else if (type === "blob") {
        response.response = new Blob(
          [base64ToBytes(result.responseBase64 || "")],
          { type: result.contentType || "" });
      } else {
        response.response = response.responseText;
      }
      if (details.onreadystatechange) {
        details.onreadystatechange(response);
      }
      if (details.onload) details.onload(response);
      return response;
    })();
    promise.catch((error) => {
      if (error && error.name === "AbortError") return;
      if (details.onerror) details.onerror(error);
    });
    return {
      abort: () => {
        if (callIdHolder.callId) gmAbort(callIdHolder.callId);
      },
      // Non-standard convenience; Tampermonkey returns only abort.
      _promise: promise,
    };
  }

  function GM_download(detailsOrUrl, name) {
    const details = typeof detailsOrUrl === "string"
      ? { url: detailsOrUrl, name }
      : detailsOrUrl;
    const callbacks = {
      onprogress: details.onprogress,
      onabort: details.onabort,
    };
    const downloadCallId = nextCallId();
    const promise = gmCall("download", {
      url: new URL(details.url, location.href).href,
      name: details.name || "",
      saveAs: !!details.saveAs,
    }, callbacks, downloadCallId);
    promise.then((result) => {
      if (details.onload) details.onload(result);
    }, (error) => {
      if (error && error.name === "AbortError") return;
      if (details.onerror) details.onerror(error);
    });
    return { abort: () => gmAbort(downloadCallId), _promise: promise };
  }

  function GM_openInTab(url, options) {
    const opts = typeof options === "boolean"
      ? { active: options } : (options || {});
    const requestId = nextCallId();
    const promise = gmCall("openInTab", {
      url: new URL(url, location.href).href,
      active: opts.active !== false,
      requestId,
    });
    promise.catch((e) => reportError(e));
    return {
      close: () => {
        gmCall("closeTab", { requestId }).catch(() => {});
      },
      closed: false,
    };
  }

  function GM_addStyle(css) {
    const style = document.createElement("style");
    style.textContent = css;
    (document.head || document.documentElement).appendChild(style);
    return style;
  }

  function GM_notification(detailsOrText, title, image, onclick) {
    const details = typeof detailsOrText === "string"
      ? { text: detailsOrText, title: title || "" }
      : (detailsOrText || {});
    // onclick callbacks cannot survive Android notifications;
    // documented in docs/PHASE4.md.
    return gmCall("notification", {
      text: details.text || "",
      title: details.title || "",
    });
  }

  function GM_setClipboard(text, type) {
    return gmCall("setClipboard", {
      text: String(text), type: type || "text",
    });
  }

  function GM_registerMenuCommand(label, callback, accessKey) {
    const commandId = nextCallId();
    menuCallbacks.set(commandId, callback);
    gmCall("registerMenuCommand", {
      label: String(label), commandId,
    }).catch((e) => reportError(e));
    return commandId;
  }
  function GM_unregisterMenuCommand(commandId) {
    menuCallbacks.delete(commandId);
    return gmCall("unregisterMenuCommand", { commandId });
  }

  function GM_getResourceText(name) {
    return Object.prototype.hasOwnProperty.call(resources, name)
      ? resources[name] : null;
  }
  function GM_getResourceURL(name) {
    const body = GM_getResourceText(name);
    if (body == null) return null;
    return "data:text/plain;base64," +
      btoa(unescape(encodeURIComponent(body)));
  }

  function GM_log(message) {
    scriptConsole.log(message);
  }

  const GM_info = bundle.info;
  function Makoa_newIdentity() {
    return gmCall("newIdentity", {});
  }
  function Makoa_getDetectedMedia() {
    return gmCall("getDetectedMedia", {});
  }
  function GM_cookie() {
    throw new Error(
      "GM_cookie is not supported in Makoa (private-mode " +
      "sessions; cookie access would break isolation)");
  }

  const GM = {
    info: GM_info,
    setValue: GM_setValue,
    getValue: (key, defaultValue) =>
      Promise.resolve(GM_getValue(key, defaultValue)),
    deleteValue: GM_deleteValue,
    listValues: () => Promise.resolve(GM_listValues()),
    addValueChangeListener: GM_addValueChangeListener,
    removeValueChangeListener: GM_removeValueChangeListener,
    xmlHttpRequest: GM_xmlhttpRequest,
    download: GM_download,
    openInTab: GM_openInTab,
    addStyle: GM_addStyle,
    notification: GM_notification,
    setClipboard: GM_setClipboard,
    registerMenuCommand: GM_registerMenuCommand,
    unregisterMenuCommand: GM_unregisterMenuCommand,
    getResourceText: (name) =>
      Promise.resolve(GM_getResourceText(name)),
    getResourceUrl: (name) =>
      Promise.resolve(GM_getResourceURL(name)),
    log: GM_log,
  };

  const scopeNames = [
    "GM_setValue", "GM_getValue", "GM_deleteValue", "GM_listValues",
    "GM_addValueChangeListener", "GM_removeValueChangeListener",
    "GM_xmlhttpRequest", "GM_download", "GM_openInTab",
    "GM_addStyle", "GM_notification", "GM_setClipboard",
    "GM_registerMenuCommand", "GM_unregisterMenuCommand",
    "GM_getResourceText", "GM_getResourceURL", "GM_log",
    "GM_info", "GM_cookie", "GM",
    "Makoa_newIdentity", "Makoa_getDetectedMedia",
    "unsafeWindow", "window", "document", "location", "navigator",
    "console",
  ];
  const scopeValues = [
    GM_setValue, GM_getValue, GM_deleteValue, GM_listValues,
    GM_addValueChangeListener, GM_removeValueChangeListener,
    GM_xmlhttpRequest, GM_download, GM_openInTab,
    GM_addStyle, GM_notification, GM_setClipboard,
    GM_registerMenuCommand, GM_unregisterMenuCommand,
    GM_getResourceText, GM_getResourceURL, GM_log,
    GM_info, GM_cookie, GM,
    Makoa_newIdentity, Makoa_getDetectedMedia,
    pageWindow, window, document, location, navigator,
    scriptConsole,
  ];

  try {
    for (const requireEntry of bundle.requires || []) {
      new Function(...scopeNames, requireEntry.body)(...scopeValues);
    }
    new Function(...scopeNames, bundle.source)(...scopeValues);
  } catch (e) {
    reportError(e);
  }
}
