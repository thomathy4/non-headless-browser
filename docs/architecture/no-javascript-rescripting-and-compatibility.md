# No-JavaScript Rescripting and Compatibility Architecture

Status: implementation contract; current branch implementation status is recorded below  
Baseline: `main` at `7aec30ca462211eba8c352537ea2fef75728586d`

## Governing rule

JavaScript is never executed by this browser. It may be received, retained as inert source material, tokenized, parsed, inspected and translated into a supported HTML/native-browser equivalent. No WebView JavaScript runtime, evaluator, JavaScript interface, event-handler execution, or hidden scripting engine is permitted.

This is not a JavaScript-free network. Script resources may be part of an original response and must remain distinguishable from the browser-generated representation. Their presence does not authorize execution.

## Three separate records/layers

1. **Original resource receipt** — the bytes actually received, request/response metadata, redirect chain, timestamps, source URL, media type and cryptographic digest. Never rewrite this record to make it look like a translated page.
2. **Analysis and translation** — inert source inspection, structural HTML parsing, recognition of known behaviour patterns, translation decisions, unsupported-feature reports and translator version.
3. **Derived HTML representation** — a browser-owned HTML document and ordinary browser-native actions. It links back to the receipt and translation record. It is not an original server response.

Rendered DOM snapshots are a fourth, distinct derived representation if retained. They must never be labelled as original receipts.

## Translation model

The translator is a bounded compatibility system, not an arbitrary JavaScript interpreter. It recognizes documented patterns and maps them to:
- HTML hyperlinks and navigation;
- HTML forms and GET/POST requests handled by browser-owned networking;
- declarative HTML elements such as `details/summary`;
- native browser controls and state;
- static HTML generated from safely parsed response data;
- explicitly unsupported behaviour with a visible explanation.

Source scripts, inline event attributes, and `javascript:` URLs are inert input. The parser must not evaluate them, invoke them, or pass them to a runtime. Unknown or ambiguous patterns are preserved as source evidence and marked unsupported. Never claim semantic equivalence unless a test establishes it.

## Google Search first adapter

The first narrow compatibility case is ordinary web search:
1. Browser search input becomes an HTTPS GET request to `https://www.google.com/search?q=<encoded query>`.
2. The response is received by browser-controlled networking; JavaScript remains disabled.
3. The response bytes and available HTTP metadata are retained as a receipt independently of any transformation.
4. A Jsoup-based static parser extracts only recognized result anchors and headings. It rejects non-HTTP(S) destinations and script URLs, deduplicates destinations, and does not load or execute page scripts.
5. The adapter emits a self-contained HTML results document with ordinary links and a normal search form.
6. The derived document stores a reference to the receipt and adapter version. Offline availability depends on storing the required representation and resources; it must not be implied merely because HTML was generated.

Google changes markup and may return consent, CAPTCHA, regional, or other non-results pages. The adapter must detect an unrecognized response and show an honest diagnostic rather than fabricate results. The initial parser is a prototype and requires live-response validation.

## Security boundaries

- Do not enable WebView JavaScript to improve compatibility.
- Do not install a JavaScript bridge or evaluate source strings.
- Treat remote HTML, scripts, URLs, headers and extracted text as untrusted.
- Only allow HTTP(S) destinations in generated links; reject `javascript:`, `file:`, `content:` and unknown schemes.
- Do not turn a domain-lock UI option into a claim of full subresource/network isolation.
- Browser-owned requests need redirect validation and DNS/connection-level protections before production use. A top-level navigation callback is not a network firewall.
- Use explicit request timeouts, response-size limits, content-type checks and bounded parsing.
- Preserve the exact received bytes before parsing or normalization.

## Current implementation boundary

The Google Search workflow is now connected to the address bar on branch `work/html-rescripting-google-search`:

- Plain-text address-bar input is treated as a search query; explicit HTTP(S) addresses continue to navigate as URLs.
- Direct Google `/search?q=...` navigation and the generated HTML GET search form are routed through `GoogleSearchWorkflow`, not loaded as Google's JavaScript-dependent page.
- The workflow retrieves the response using `BrowserHttpClient` on a background executor, stores the original response receipt before parsing, and stores the derived HTML page separately.
- The browser opens that stored HTML representation through its reserved Local Web origin. Search result links remain ordinary HTTP(S) links; selecting one establishes the new domain-lock root.
- The request uses the browser's current WebView user-agent string. WebView JavaScript remains disabled.

This is the first UI integration, not proof that Google's current live response will always be parseable. Google may return consent, verification, throttling, or changed markup; the adapter must show an honest empty state rather than execute scripts. The integration is GET-only and does not yet provide cookies/session parity, POST forms, or general subresource interception. The physical Android 14 runtime test remains outstanding.

## Verification evidence (2026-12-13)

- GitHub Actions run [#61](https://github.com/thomathy4/non-headless-browser/actions/runs/49120596419) completed successfully on branch `work/html-rescripting-google-search` at commit `fb77908490b59a6bb817476f213e5fd7a8e507e2`.
- The `verify-and-build` job completed its tests, Android lint, debug APK assembly, and artifact upload successfully.
- This CI result verifies the automated build/test pipeline only. It does not establish that current live Google responses are parseable or that the app has been installed and exercised on physical Android 14 hardware.
- Debug APK artifact: [non-headless-browser-debug-apk](https://github.com/thomathy4/non-headless-browser/actions/runs/49120596419/artifacts/16678673913) (artifact retention expires 2026-12-27).

## Remaining implementation sequence

1. Validate the integrated Google flow against live Google responses, including consent/verification and changed markup.
2. Improve the bounded Google adapter based on actual preserved response receipts; do not add a JavaScript runtime.
3. Extend browser-owned retrieval to subresources and other supported request types with explicit receipt/provenance handling.
4. Add cookie/session handling and safe native form support where required.
5. Test installation, search, result navigation, domain-lock behavior, and Back/Forward on the Android 14 device.

## Acceptance criteria

A passing build alone is insufficient. Acceptance requires:
- automated proof that generated output contains no executable scripts or event handlers;
- no WebView JavaScript enablement anywhere in the application;
- tests proving only HTTP(S) result destinations survive;
- source receipt and derived representation stored separately;
- tests for unrecognized/blocked Google responses;
- successful real-device search, navigation and Back behaviour;
- honest offline status for uncaptured dependencies.


## Browser-owned networking and original receipt implementation

Implementation status on branch `work/html-rescripting-google-search`:

- `BrowserHttpClient` performs GET requests outside WebView and disables automatic redirects.
- Each redirect is resolved and validated before a subsequent connection is opened. Only HTTP(S) URLs with a valid host and no embedded user credentials are accepted; HTTPS-to-HTTP downgrade redirects and redirect loops are rejected.
- Connect/read timeouts, a maximum redirect count, and an 8 MiB response-entity cap are enforced. The client requests identity content encoding.
- The final response entity bytes are copied into an immutable receipt value before any parser is called. The receipt carries request/final URLs, method, request headers set by this client, response status/headers, content type, timestamps, redirect response metadata, byte count and SHA-256.
- `LocalWebStore.saveOriginalReceipt` writes a standalone HTML receipt under the domain's local site. Original entity bytes are base64-encoded inside that HTML record, allowing byte-for-byte reconstruction without parsing or normalizing them. A receipt file cannot be overwritten through this operation. The domain index links to its receipt index.
- `OriginalReceiptStoreTest` verifies byte reconstruction, metadata, and refusal to overwrite. `BrowserHttpClientTest` uses deterministic fake connections to test redirects, downgrade rejection, loops, response limits, and defensive byte copies.

### Deliberate limits of this first networking slice

- This is a browser-owned top-level GET path, not yet a replacement for WebView's full subresource loader. CSS, images, fonts, media, form POST, cookies/session state, cache semantics, authentication flows and service-worker behaviour are not yet routed through it.
- Redirect validation is application-level. DNS resolution pinning, DNS-rebinding defenses, IP-range policy, proxy handling, certificate transparency/pinning, and a complete browser-grade connection security model are not yet implemented. The browser must not describe this slice as a full network firewall.
- The receipt preserves the HTTP response entity bytes delivered by Android's `HttpURLConnection` API with identity encoding requested; it is not a packet-level capture of TLS records or HTTP framing.
- Response size is capped at 8 MiB in this first slice. Larger resources are rejected rather than silently truncated.
- The browser-owned top-level GET client is connected to the visible address-bar/search flow through `performGoogleSearch` and `GoogleSearchWorkflow` on this branch. This does not make it a full replacement for WebView's subresource loader.
