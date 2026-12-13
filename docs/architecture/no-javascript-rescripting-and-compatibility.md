# No-JavaScript Rescripting and Compatibility Architecture

Status: implementation proposal and compatibility contract  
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

## Current baseline limitations

The existing Android app disables WebView JavaScript and has an HTML Local Web store foundation. Its current navigation path still delegates remote page loading to WebView. The Local Web snapshot writer exists but is not connected to a complete original-response receipt pipeline. This branch does not yet integrate the adapter into the Android UI or claim offline capture.

## Implementation sequence

1. Pure Kotlin search URL construction and static HTML result extraction.
2. Unit tests for encoding, unsafe destinations, duplicate links, script inertness and output escaping.
3. Browser-owned HTTP client with redirect validation, limits and receipt recording.
4. Android search UI integration that loads generated HTML only.
5. Live Google response tests (best-effort, not brittle exact-markup assertions).
6. Connect receipts and derived representations to Local Web with explicit provenance.
7. Device installation/runtime tests on Android 14.

## Acceptance criteria

A passing build alone is insufficient. Acceptance requires:
- automated proof that generated output contains no executable scripts or event handlers;
- no WebView JavaScript enablement anywhere in the application;
- tests proving only HTTP(S) result destinations survive;
- source receipt and derived representation stored separately;
- tests for unrecognized/blocked Google responses;
- successful real-device search, navigation and Back behaviour;
- honest offline status for uncaptured dependencies.
