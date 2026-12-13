# Non-Headless Browser

An Android WebView browser with JavaScript execution permanently disabled, a main-frame domain navigation lock, mobile/desktop User-Agent switching, and an HTML-native Local Web foundation.

## Browser controls

| Control | Default | Behavior |
|---|---:|---|
| Domain Lock | On | Restricts top-level navigation to the current root host and its subdomains. It is not a network firewall. |
| Desktop UA | Off | Requests desktop layouts with a Linux Chromium User-Agent. |
| Back / Forward | — | Uses the WebView navigation history. |
| Local Web | — | Opens the browser-owned HTML index for locally stored records. |

There is no JavaScript toggle, JavaScript evaluation, script re-encoder, script preservation, or JavaScript-to-native bridge. WebView JavaScript execution and DOM storage remain disabled in the application configuration.

## Architecture direction

The governing design is the user's HTML-based local web: one canonical, interconnected local HTML website per domain. Actual resource receipt records, original-resource representation, rendered snapshots, derived representations, persistent site/document identities, local navigation, and local storage organization all belong to this HTML system. A visited or downloaded website is intended to remain reviewable and navigable offline. This is intended architecture, not current product capability.

The names **HTML Layout Protocol (HLP)** and **Local Web Address and Allocation Protocol (LWAP)** are working labels from earlier drafts, not existing standards or independently approved requirements. Internet Archive/Wayback references are research context only. No Wayback records are imported, incorporated, synchronized, or integrated.

See [Local Web, Historical Navigation, and HTML Layout Architecture](docs/architecture/local-web-historical-navigation-and-html-layout.md) for the governing architecture and staged implementation path.

## Current implementation boundary

The Android application currently provides a WebView browser, top-level HTTP(S) navigation validation, an optional root-host navigation lock, mobile/desktop User-Agent selection, and an HTML-only local index/storage foundation.

The Local Web foundation is not yet connected to a native resource-receipt capture pipeline. The app does not currently claim to preserve the original HTTP response body, response headers, redirects, or immutable receipt facts. It does not yet provide a complete offline copy of visited websites or historical resource resolution. These remain implementation work, not completed capabilities.

A rendered DOM, if later introduced through a browser-native mechanism, must remain distinct from an original HTTP response and its receipt. A representation-generated timestamp must never be described as the time the browser received the original resource.

## User-submitted project baseline

The browser's governing product architecture is HTML-based. Receipts, original-resource representations, snapshots, derivatives, persistent identities, canonical local websites, navigation, and storage organization are all part of the HTML system—not separate product subsystems. HTML is not merely a display format: browser foundations, including settings, storage, and navigation, are to be built from, by, and for HTML.

Each domain is intended to have one canonical local HTML website, with interconnected pages, resources, receipts, representations, and links. Resource receipts are actual and immutable; original material, its receipt, rendered snapshots, and derived representations remain distinguishable and related. Rewritten/compiled HTML refers to original receipts through compact escape-code identifiers rather than needlessly duplicating original material. Stable local identities are distinct from remote URLs and physical storage placement.

A visited or downloaded website should remain reviewable and navigable offline. Changes accumulate as local records/revisions, with local navigation independent of the remote server. Preservation records what was legitimately delivered, respects access controls and applicable restrictions, and honestly identifies missing, blocked, dynamic, incomplete, or partly reproducible material.

Media submissions include SVG/JPEG image derivatives, inline video with conversion deferred in the earlier direction, and later algorithmic reconstruction/compression by shared patterns and parameters. An earlier direction retained original images alongside derivatives; a later direction allowed original media payloads to be discarded after verified reconstruction while retaining immutable receipt and retrieval information. These directions are preserved chronologically; no universal media-retention rule is invented here.

No Wayback record import or integration is part of this product.

## Security and privacy

- JavaScript execution is disabled in WebView and cannot be enabled through the browser UI.
- No JavaScript-to-native bridge is exposed.
- File and content URL access are disabled.
- Mixed content is blocked and WebView Safe Browsing is enabled.
- Cleartext HTTP remains enabled to support local development servers and HTTP sites; HTTP traffic is not encrypted, so HTTPS is preferable where available.
- Domain Lock restricts top-level navigation only. Third-party subresources and background requests may still contact other hosts.
- The app does not currently implement download management, cookie controls, private browsing, certificate pinning, or comprehensive subresource isolation.

## Build and verification

GitHub Actions runs unit tests, Android lint, and debug APK assembly. A successful run uploads the debug APK as a workflow artifact for 14 days. The workflow does not publish a GitHub Release or signed production APK.

Requirements: Android 8.0 (API 26)+, Android SDK 34, JDK 17, and Gradle 8.7.

CI success does not establish physical-device installation or runtime compatibility; those require separate testing.
