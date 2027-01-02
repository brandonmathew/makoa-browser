# Phase 6 — content-script native messaging (v1.0.2)

## Device evidence (Brandon's S25, v1.0.1)

- Tor bootstrap 100%, proxy prefs verified, bridge extension
  installed 0.5.1, native port connected: yes.
- Media detections: 15 — background `webRequest` path works,
  including background `sendNativeMessage` fallback.
- Content-script pages: 0. Last snapshot error: `timeout`.
- Log: one `native port disconnected`, then repeated
  `page-snapshot: timeout`. Auto-detect timed out even after
  reload-retry.

Timeout (not a sendMessage rejection, not `no-active-tab`)
plus content-ready never counted, while background native
messaging demonstrably worked, pointed at the content-script
reply path specifically.

## Root cause (primary sources)

Mozilla's GeckoView WebExtensions documentation
(mobile/android/docs/geckoview/consumer/web-extensions.rst):

> To receive messages from the background script, call
> `setMessageDelegate` on the `WebExtension` object.
> `SessionController.setMessageDelegate` allows the app to
> receive messages from content scripts.

```java
session.getWebExtensionController()
    .setMessageDelegate(extension, messageDelegate, "browser");
```

And: content scripts may send native messages only with
`nativeMessagingFromContent` in the manifest (we had it).
Bug 1546726 confirms the same split: listen to content-script
messages via the session delegate, not
`WebExtension.setMessageDelegate`.

Makoa registered **only** the extension-level delegate.
Therefore every `sendNativeMessage` from `content.js`
(`content-ready`, `page-snapshot`, content media reports,
relayed webRequest detections) was dispatched to the session
messenger with no delegate registered and never reached
Kotlin. The background's collect handler awaited a reply that
could never arrive, so native hit its 10s timeout with no
`page-snapshot-error` — exactly the device log.

Ruled out from primary sources:

- Manifest `incognito` absence: `"spanning"` is the Firefox
  default; built-in extensions are granted private-browsing
  access by default unless they opt out with
  `"incognito": "not_allowed"` (Bug 2054102, fixed in 155;
  GeckoView 162 is well past that). We now declare
  `"incognito": "spanning"` explicitly anyway.
- `setAllowedInPrivateBrowsing`: controls whether an
  extension may run in private browsing (GeckoView changelog,
  Bug 1599139); we call and await it. It was not the missing
  piece — background/webRequest already observed private-tab
  requests on device.
- Message contract/requestId: Kotlin sends string
  `snap-<nanoTime>`, background/content pass it through
  unchanged, Kotlin matches by exact string. No typing bug.

## Fix (v1.0.2, extension 0.5.2)

1. Register the session-level message delegate for every
   session, existing and future, once the bridge extension
   is installed.
2. Collection no longer depends solely on the declarative
   content script: background runs a self-contained collector
   via `tabs.executeScript` and replies over background
   native messaging; content-script collect is the fallback.
   Every await is timeout-bounded and collect always replies
   `page-snapshot` or `page-snapshot-error` — never silence.
3. Native port reconnects with backoff; heartbeat every 30s;
   diagnostics show last collect path, last bridge message,
   last content-ready time.
4. Inject-proof and tab lookup awaits are bounded too.

## Still device-unproven

Content-script pages > 0, auto-detect on a real listing,
media badge via content relay, injection proof. Brandon's
retest decides; CI proves compile/tests/screenshots only.

## Sources

- GeckoView consumer docs, web-extensions.rst (Mozilla):
  background vs session `setMessageDelegate`,
  `nativeMessagingFromContent` requirement.
- Bug 1546726: ALLOW_CONTENT_MESSAGING doc correction —
  content-script messages via session delegate.
- Bug 2054102: built-ins granted private-browsing access by
  default unless `incognito: not_allowed`.
- GeckoView API changelog: `setAllowedInPrivateBrowsing`
  (Bug 1599139).
- MDN manifest `incognito`: `"spanning"` is the default.
