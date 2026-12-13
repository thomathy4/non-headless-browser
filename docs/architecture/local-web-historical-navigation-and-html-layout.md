# Local Web, Historical Navigation, and HTML Layout Architecture

**Status:** User-submitted project baseline, consolidated and locked as the governing design direction on 2026-11-18; implementation remains staged and incomplete.
**Scope:** Browser-wide architecture for the local counterpart of each visited domain.
**Working labels:** “HTML Layout Protocol” (HLP) and “Local Web Address and Allocation Protocol” (LWAP) are names used in earlier assistant-authored drafts only. They are not existing standards and are not independently approved requirements.

## 0. User-submitted baseline and authority

This section records the user's submissions and corrections. It takes precedence over assistant-generated examples, terminology, implementation suggestions, and earlier drafts wherever they conflict.

### Governing requirements

1. The browser is both a means of visiting the live web and a locally navigable, durable record of the web it has received.
2. **HTML is the basis of the product.** The user's explicit correction is that all of the following are HTML: actual resource receipt records; the representation and organization of original resources; rendered snapshots; derived representations; persistent site and document identities; each domain's canonical local website; local navigation; and local storage organization. Browser foundations, including settings, storage, and navigation, are also to be built from, by, and for HTML. These are not separate product subsystems presented as independent archive/database/file-manager products.
3. Each domain has one canonical local HTML website, interconnected through its pages, resources, records, and links.
4. Each received resource has an actual, immutable receipt record. Original resource material, its receipt record, a rendered snapshot, and any rewritten, compiled, or reconstructed derivative are distinguishable and related in HTML.
5. Rewritten or compiled HTML refers to original receipt records through compact escape-code identifiers rather than duplicating original material unnecessarily.
6. Site and document identities are persistent. They do not depend on the current remote URL, current page layout, or physical storage placement.
7. A visited or downloaded website should remain locally reviewable and navigable offline. Page changes accumulate as records/revisions; local Back/history navigation must not depend on the remote server.
8. Preserve what was legitimately delivered to the browser while respecting access controls and applicable restrictions. Record incomplete, blocked, dynamic, missing, or partly reproducible material honestly.
9. The browser's own receipts and local history are its own record. Internet Archive/Wayback research is not authorization to import, incorporate, synchronize, or integrate Wayback records. No Wayback integration is part of this agreed product direction.
10. The user controls retention, review, and revisiting. Assistant proposals are not product decisions unless the user accepts them.

### Original media submissions and later refinement

- An earlier media submission specified retaining original images alongside SVG/JPEG derivatives; video was to be embedded inline, with conversion deferred.
- A later media-design direction described using original media as reconstruction input, allowing the original payload to be discarded after successful verification while preserving its immutable receipt and evolving remote-retrieval record. A failed or unverified reconstruction must not be treated as successful.
- The user also proposed discovering repeated/shared structures across sampled media and storing reusable patterns once, referenced by timing, placement, transformation, and other parameters.
- These dated directions are preserved together. Do not silently collapse them into a universal retention rule for every media type; apply the specific later direction only where it clearly governs, and preserve any unresolved retention choice as unresolved.

### Consent and scope

The user has explicitly consented to technical review, correction of the Android source, preparation of a working APK, and the previously identified paired deliverables: (1) a working HTML prototype and (2) the HTML re-encoder upgrade. In the current instruction, the user has also authorized consolidating this baseline, correcting the project background and repository documentation accordingly, and locking the resulting user-submitted requirements as the governing design baseline.

This consent applies to the existing project record and the current working branch. It does not authorize merging the pull request, changing `main`, publishing or distributing a release, changing account permissions, or adding unrelated features. Those remain separate actions requiring their own authorization.

### What is implemented versus intended

The current Android application is an early WebView browser with JavaScript execution permanently disabled, a top-level navigation domain lock, and an HTML-native Local Web index/storage foundation. The browser does not evaluate page code, expose a JavaScript toggle, extract rendered DOM through script evaluation, preserve script source, or re-encode event handlers. The Local Web foundation is not yet connected to a native resource-receipt capture pipeline. The application does not yet provide the persistent HTML receipt system, complete resource receipt, canonical per-domain local website populated from received resources, or complete offline local-web navigation described above. Do not describe intended architecture as completed functionality.

## 1. Governing idea

The browser is both a way to visit the live web and a locally navigable record of the web it has received.

Each domain receives one canonical local website inside the browser. That local website is an interconnected set of HTML documents and resources, rooted in one canonical site document. It is not an impersonation of the remote origin. It is the browser's own, clearly identified representation of material legitimately delivered to it.

**HTML is the product's representational and organizing basis, not merely the language used to display pages.** Receipt records, original-resource representation, rendered snapshots, derived representations, persistent identities, canonical local websites, navigation, and storage organization belong to the HTML system. Rewritten HTML carries or references the information needed to inspect, navigate, reconstruct, and understand the local web.

The user should not have to leave the page to reach a separate archive manager or history tool. The page's own rewritten HTML provides these capabilities inline.

## 2. One local website per domain

A domain has one stable local site identity and one canonical entry point. Its pages, revisions, resources, indexes, and records are interconnected through local hypertext.

Illustrative structure:

```text
Local Web
└── example.com
    ├── Site.html                 canonical site entry point
    ├── Home.html
    ├── About.html
    ├── Articles/
    ├── Resources/
    ├── History/
    ├── Layouts/
    └── Address-Index.html
```

This is a logical HTML website, not a requirement that every payload be stored as a separate user-visible file. Physical storage may use shared resources, chunks, and indexes while the user encounters one coherent local website.

The local site remains available offline. It can also offer an explicit route to request the current live page. Local and remote identities remain distinct.

## 3. Rewritten HTML is the complete navigable representation

For each received page, preserve the original receipt and create a rewritten HTML representation. The rewritten document enriches the page without silently changing the meaning of its original content or links.

It can contain or reference:

- Stable local site, document, and revision identities.
- Original URL, final URL, redirects, capture time, and relevant response metadata.
- The original link text, destination, position, and surrounding context.
- Historical captures of each destination, where known.
- Current remote destination, where applicable.
- Local reconstruction address and availability.
- Resource dependencies, provenance, integrity information, and missing-resource notices.
- Layout choices and revision history.
- Browser-generated technical observations, distinguished from source content and user annotations.

The original HTML remains a distinct preserved receipt. Rewritten HTML is a derived representation and must link back to the original receipt. It must not pretend that browser-generated material came from the website.

## 4. Hyperlinks are historical navigation records

A hyperlink is more than a URL. It has original meaning and context, and it may have multiple possible destinations across time.

**HLP principle: Every hyperlink is a navigable historical record, not merely a pointer to another URL.**

The ordinary page remains readable. An inline HTML dropdown or expandable section can expose the link's historical and local information. The browser does not need to replace every visible link label; it can add a native disclosure control adjacent to the link or provide an integrated link-details view.

Illustrative HTML:

```html
<details class="link-history">
  <summary>Historical versions of this destination</summary>
  <ul>
    <li>
      <a href="local://site-id/document-id/revision-id">
        2004 capture — About this page
      </a>
      <p>
        Captured: 2004-06-18.
        Original destination: https://example.com/about
        Local record: available.
        Historical resources: 12 available; 2 missing.
      </p>
    </li>
    <li>
      <a href="local://site-id/document-id/revision-id">
        2008 capture — About this page
      </a>
      <p>
        Captured: 2008-09-03.
        Original destination: https://example.com/about
        Local record: available.
        Historical resources: 18 available; none known missing.
      </p>
    </li>
    <li>
      <a href="https://example.com/about">
        Current live page
      </a>
      <p>Requests the current remote representation.</p>
    </li>
  </ul>
</details>
```

All addresses and dates above are illustrative. The local URI syntax is a placeholder until the local addressing protocol is specified.

Each link record should retain, where available:

1. Original displayed text and destination.
2. Original document identity and link location/context.
3. Historical destination identity and capture candidates.
4. The exact historical revision selected for navigation.
5. Current live destination, clearly distinguished from historical copies.
6. Local availability, completeness, and provenance.
7. Missing, uncertain, or inferred relationships.

A page captured in 2004 should normally resolve its historical links against the best corresponding historical representations, not silently send the user to today's pages. Where no corresponding capture exists, say so. An approximate/nearest capture may be offered only when clearly labelled as approximate and dated.

## 5. Historical page sets and honest replay

A historical page is not just its top-level HTML. It is a page-set: the document plus the resources and relationships used to render it.

A page-set manifest is itself an HTML document. It records:

- The page revision and its capture timestamp.
- Each dependency and its own capture timestamp.
- Original and final resource URLs where known.
- Which resources are locally present, shared, reconstructed, missing, blocked, or unavailable.
- Any differences between the page timestamp and dependency timestamps.
- Whether the view is an exact capture, a partial replay, or an approximate reconstruction.

A capture may have dependencies collected at different times. Preserve those individual times rather than falsely presenting the bundle as perfectly simultaneous.

**Never silently substitute a live resource or a different historical date into a historical page.** If the exact resource is missing, mark it missing. If the user chooses an approximation, disclose the substitution in the page itself.

General research about historical replay illustrates that page dependencies can be missing and fallback behavior can obscure gaps. This browser's own records must disclose missing material and must not invent historical records or dates. This principle does not introduce Wayback as a source or product integration.

## 6. Time and revision model

Keep separate concepts separate:

- **Received time:** when this browser received the resource.
- **Server-reported time:** a timestamp supplied by the remote system, if any.
- **Capture time:** when a local capture operation occurred.
- **First/last observed:** the browser's observation interval.
- **Revision time:** when the local representation was generated or updated.
- **Historical target time:** the time the user wants to inspect.

A page revision is addressable and immutable once committed as a historical record. The current-page pointer may advance, but earlier revisions are not overwritten.

A revision should identify its source receipt, transformation/reconstruction process, dependencies, and completeness. Changes to content, resource mappings, layout definitions, or reconstruction algorithms should be documented as revisions.

## 7. HTML as the complete local-web system

Earlier assistant drafts used “HTML Layout Protocol” (HLP) as a working label for these conventions. That label is not a separate protocol requirement and is not an independently approved product specification. The user's requirement is the substance: the local-web system is HTML, including its receipts, resource representations, snapshots, derivatives, persistent identities, canonical per-domain websites, navigation, and storage organization.

HTML is not a decorative front end over a separate archive/database/file-manager product. The HTML documents are the local web's records, relationships, indexes, identity declarations, navigation surfaces, and storage-organization representations. Browser implementation may use internal mechanisms to render and persist HTML efficiently, but those mechanisms do not replace the HTML system or become a separate user-facing product architecture.

Its purpose is to keep the complete local web understandable and navigable through HTML:

| Concern | HTML-first representation |
|---|---|
| Identity | HTML metadata and stable local identifiers |
| Document structure | Semantic HTML |
| Navigation | Hyperlinks and native disclosure elements |
| Link history | Inline HTML link records and historical choices |
| Layout | Embedded `<style>` rules and HTML layout metadata |
| Graphics | Inline SVG within HTML |
| Revisions | HTML revision records and links |
| Provenance | HTML receipt and transformation records |
| Resource relationships | HTML links and compact resource references |
| Address directory | HTML tables/indexes |
| Storage visualization | Inline SVG allocation maps |
| Completeness | HTML status records and visible explanations |

HTML remains the common document, semantic, record, relationship, identity, navigation, and organization structure. CSS may be embedded in HTML for presentation. SVG may be embedded in HTML for scalable graphical representation, in keeping with the user's media submissions. The browser should not introduce a separate proprietary document format or independent product surface for metadata, layout, history, indexes, receipts, identity, or local storage organization.

The user's explicit requirement is that the local browser system described here—including receipts, resource representation and relationships, snapshots, derivatives, identities, navigation, and storage organization—is HTML. Apply the user's specific media submissions within that HTML-based system; do not replace the agreed product architecture with separate non-HTML product surfaces or assume an unapproved alternative representation.

### Layout independence

Content identity must not depend on its current layout. A page may offer:

- Original-like layout.
- Compact layout.
- Reading layout.
- Media-focused layout.
- Accessibility-oriented layout.
- User-adapted layout.

Changing layout must not change the identity of the underlying page revision or duplicate its content. Layout definitions and changes are themselves addressable and historically documented.

## 8. HTML local addressing and storage organization

The user's local addressing and storage organization are represented and navigated through the HTML local web. Earlier assistant drafts called one possible internal allocation convention “LWAP”; that name is not an independently approved protocol requirement. The requirement is persistent HTML-based local identity, addressing, and organization independent of remote URLs and physical placement.

Three address layers remain distinct:

1. **Remote address:** the URL used to request a resource from the web.
2. **Local logical address:** the stable identity of the browser's local representation.
3. **Physical storage address:** where the bytes currently reside on the device.

The local logical address must survive remote URL changes, page revisions, deduplication, and physical relocation.

LWAP is a working proposal for browser-internal addressing and allocation. Its concepts include:

- Stable site, document, resource, and revision identifiers.
- Logical extents/chunks with byte-level addressability.
- Sparse pre-addressed ranges, allocated as content arrives.
- Shared storage for identical resources, with multiple logical references.
- Append-first allocation and atomic index updates.
- Integrity checks and resumable writes.
- An HTML address directory mapping logical addresses to documents, resources, and extents.
- An optional inline SVG map for visualizing allocation.

The HTML address/index documents are part of the local website itself, not merely a view layered over a separate user-facing storage product. Address ranges and chunk/extent details may be represented compactly in HTML; there is no requirement to create one metadata record per byte. Fixed-size allocation units and variable logical content boundaries remain distinct design decisions.

Local addresses are resolved internally. LWAP identifiers are never sent to remote websites and do not replace HTTPS, TLS, or remote-origin semantics.

## 9. HTML resource receipts, originals, snapshots, derivatives, and media

Each resource legitimately received has an actual, lightweight, immutable receipt record represented in the HTML local web. The original resource, receipt record, rendered snapshot, rewritten/compiled form, and reconstructed or otherwise derived representation remain distinguishable and related through HTML. Rewritten/compiled HTML refers to original receipts using compact escape-code identifiers rather than duplicating original material unnecessarily. Keep source identity, receipt facts, transformations, and evolving retrieval knowledge distinct.

For resources that are reconstructed:

- Preserve the receipt and provenance record.
- Keep a record of the original remote locator, final URL, redirect history, receipt time, MIME type, size, checksum when available, referring page, and relevant response metadata.
- Keep the reconstruction identity, algorithm/version, verification result, and local address.
- Allow the remote retrieval record to evolve as locations move or retrieval attempts succeed/fail.
- Do not imply that future retrieval is guaranteed; remote servers can remove, restrict, or relocate resources.
- Where reconstruction is verified, the reconstructed representation may replace the original payload in normal local use. The original payload need not be kept permanently unless the user chooses to retain it.
- Do not discard temporary source data after a failed or unverified reconstruction if it is needed to retry or explain the failure.

For graphical media, the design direction is SVG-based graphical representation in the browser's displayed local experience. Raster source media may be temporary reconstruction input and may be discarded after successful verification according to the retention policy. SVG itself does not guarantee smaller storage or photographic fidelity; actual reconstruction and compression must be benchmarked on the target Android device.

The user's audio/media submissions are preserved as submitted: encoded audio may remain in its appropriate media encoding, while its receipt, identity, relationships, waveform, timeline, and local presentation belong to the HTML system. SVG can express waveforms and visual timelines; it is not itself a decoder for arbitrary audio codecs. Media reconstruction should identify repeated structures and store shared patterns once, with HTML references/parameters for timing, placement, transformation, and other relationships. Audio timing must be sample-accurate and need not align to video frame boundaries.

## 10. Provenance and evidence boundaries

Keep these categories distinct in the local HTML:

1. **Source content:** material received from the remote resource.
2. **Browser observations:** requests, responses, redirects, cookies, resource use, measured behavior, and capture limitations.
3. **Browser transformations:** rewritten HTML, local URL mapping, reconstruction, layout, and local substitutions.
4. **User annotations and preferences:** private user-authored material.

Browser observations should say what was observed and how it is known. Distinguish measured facts from inferences and unverifiable claims. The browser must not speak for the user or treat its own technical commentary as source content.

A preserved page should disclose whether it is complete, partial, blocked, dynamic, reconstructed, or dependent on unavailable resources. Preservation does not depend on a website approving the act of preserving material already legitimately delivered, but the browser must respect access controls and applicable restrictions.

## 11. Internet Archive and Wayback research

Internet Archive/Wayback material in this document is research context only. The user has explicitly said that incorporating Wayback records is not part of this project direction. No import, incorporation, synchronization, or runtime integration of Wayback records is authorized or planned by this baseline.

Relevant mechanisms and references:

- [Wayback Machine Help Center](https://help.archive.org/help/using-the-wayback-machine/) — historical page lookup, Save Page Now, and known replay limitations.
- [Wayback CDX Server API](https://github.com/internetarchive/wayback/tree/master/wayback-cdx-server) — capture indexes with URL, timestamp, MIME type, status, digest, and length fields.
- [Memento: Time-Based Access to Resource States (RFC 7089)](https://www.rfc-editor.org/rfc/rfc7089) — time negotiation, Mementos, TimeMaps, and related concepts.
- [Webrecorder pywb](https://pywb.readthedocs.io/) — WARC-based replay and rewriting of URLs in archived HTML, CSS, and HTTP headers.
- [HTML Living Standard](https://html.spec.whatwg.org/) — native HTML document, hyperlink, and resource model.
- [CSS specifications](https://www.w3.org/Style/CSS/) — presentation and layout mechanisms.

Research-derived lessons:

- A saved top-level page does not guarantee that all dependencies were captured.
- JavaScript-generated navigation and server-dependent interactions may not replay faithfully.
- URL rewriting is central to replaying archived content without sending the user to the wrong origin.
- Historical replay needs explicit date/resource provenance and honest missing-resource handling.
- The browser's own archive should not silently fall back to live content when a historical dependency is unavailable.

These sources are research references only. They do not create a product dependency or authorize incorporation of Wayback records. HLP and LWAP remain assistant-used working labels, not existing standards and not independent user-approved requirements.

## 12. Strict no-JavaScript boundary

The user's later explicit correction supersedes the earlier proposal to inspect, preserve, or re-encode scripts and event handlers:

- The application contains no JavaScript implementation, evaluator, interpreter, toggle, or script-preservation/re-encoding feature.
- WebView JavaScript execution remains explicitly disabled in native configuration and cannot be enabled through the browser UI.
- The application does not call `evaluateJavascript()` or use page-authored code to inspect or control the browser.
- Script elements and inline event handlers are not retained as executable or inspectable source by a browser capture pipeline.
- No JavaScript-to-native bridge is exposed.
- Local archived HTML is not automatically trusted merely because it is stored locally.
- The local site's trusted origin and the untrusted remote page origin must remain separate.
- No automatic form submission, purchase, credential use, or other consequential transaction.
- Browser-generated technical reports remain separate from private user records and are not transmitted externally without separate authorization.

## 13. Implementation status and staged path

This document records architecture, not completed implementation. The current Android app is an early WebView browser with JavaScript execution disabled, top-level navigation validation and domain locking, mobile/desktop User-Agent selection, and an HTML-native Local Web index/storage foundation. It does not yet implement actual HTML receipt records, a native capture pipeline for resources actually received, persistent per-domain sites populated with those receipts, complete offline local navigation, temporal resolution, or media reconstruction.

Suggested staged work:

1. **HTML receipt and identity records:** define actual resource receipts, persistent site/document/resource/revision identities, and the distinctions among original resources, rendered snapshots, and derived representations.
2. **Canonical per-domain HTML website:** create one stable local HTML root per domain, with the domain's documents, resources, records, and links interconnected.
3. **HTML local addressing and storage organization:** represent stable logical addresses, resource references, shared content, and allocation information within the local HTML system.
4. **HTML rewriting and link relationships:** generate self-describing HTML that preserves original links, compact receipt references, provenance, and page context.
5. **Offline local navigation:** resolve local documents and resources without a remote server; add exact historical revision navigation and explicit missing-resource states.
6. **HTML revision and page-set records:** preserve dependencies, their individual timestamps, completeness, and changes without overwriting earlier records.
7. **HTML layouts and presentation:** provide multiple layouts without changing content identity or duplicating the underlying page.
8. **Media reconstruction:** apply the user's submitted media directions, verify reconstructions, preserve receipt/retrieval records, and benchmark fidelity, storage, processing time, memory, and device thermals.
9. **Security and privacy review:** validate local/remote origin separation, permissions, user consent, and action execution boundaries.

Each stage should be separately testable. No stage should be described as implemented until source changes and verification demonstrate it.

## 14. Acceptance principles

The architecture is consistent with the user's established direction only if:

- One local website exists per domain, with one canonical HTML entry point.
- Rewritten HTML carries or references the information needed to understand the page and its links.
- Historical choices appear within the page's own HTML interface.
- Historical links resolve to historical local representations when available.
- Missing or approximate historical material is disclosed, never silently substituted.
- Original receipts, derived representations, and user annotations remain distinguishable.
- Logical local addresses survive physical storage changes and remote URL changes.
- Receipt records, original-resource representation, snapshots, derivatives, persistent identities, canonical local sites, navigation, and storage organization are all represented and connected through HTML, as the user expressly required; media payload handling follows the user's specific media submissions.
- Local records remain available offline without depending on the Internet Archive.
- Security, consent, and provenance boundaries remain explicit.


### Implementation update — 2026-11-27

The first persistent Local Web vertical slice is implemented on `work/android-browser-review-fixes`:

- The browser can save its script-neutralized rendered-DOM snapshot as an HTML revision.
- A root `index.html` lists local sites; each domain has one canonical site `index.html`; each saved source URL has a document `index.html`; each save creates a new revision HTML file.
- Site, document, and revision identities are stored in HTML metadata. Repeated saves of the same normalized source URL reuse the site and document identifiers and create a new revision. Cross-URL document identity correlation is not implemented.
- The saved representation records its source URL, generation time, and SHA-256 digest of the captured rendered HTML before local metadata was added.
- The Local Web screen uses the reserved `https://local.browser.invalid/` origin. Requests to that exact host are served from HTML files under the app's private Local Web directory; path traversal is rejected.
- The Local Web index, site, document, and revision links are navigable without the remote server.

**Evidence boundary and remaining work:** This is persistence of a derived rendered-DOM snapshot, not capture of the original HTTP response. It does not record the original response body, response headers, or actual resource receipt facts. It does not yet capture resource dependencies, provide complete offline replay, rewrite all remote resource references, correlate identity when a remote URL changes, implement the user's logical address allocation model, or resolve historical links. A saved page may still refer to external resources and therefore may not render completely offline. Script/event neutralization remains explicitly distinct from a complete HTML sanitizer.

Current stage assessment:
- Stage 1 (receipts and identity): partial — persistent site/document/revision identities and derived-representation records exist; original-resource receipts remain unimplemented.
- Stage 2 (canonical per-domain HTML website): first slice implemented — root and per-domain HTML indexes are persisted.
- Stage 3 (local addressing/storage organization): not implemented beyond the current UUID identities and HTML directory links.
- Stage 5 (offline navigation): local index/document/revision navigation is implemented; complete page/resource replay is not.
- Stage 6 (revision/page-set records): snapshot revision history is implemented; dependency page-set records are not.

The feature branch and PR remain isolated from `main`. CI and device verification must be reported separately from source implementation.


### Strict no-JavaScript implementation correction — 2026-12-13

The user's explicit requirement is that the Non-Headless Browser contain no JavaScript whatsoever. This correction supersedes the earlier 2026-11-18 and 2026-11-27 implementation descriptions where they proposed or recorded script neutralization, script-source preservation, or rendered-DOM extraction by WebView script evaluation. Those earlier entries remain as historical records of the implementation at the time; they are not current requirements.

The PR #1 working branch was revised to remove the JavaScript UI switch, the WebView `evaluateJavascript()` capture path, the script/event-handler re-encoder and its tests, and the Snapshot HTML UI control. WebView JavaScript execution remains explicitly set to false as a native security setting. The Local Web store is not yet connected to a native receipt-capture pipeline; the removed snapshot feature must not be represented as completed functionality. No original-resource receipt or physical-device behavior is claimed by this correction.
