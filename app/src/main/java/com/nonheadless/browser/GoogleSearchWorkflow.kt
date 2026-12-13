package com.nonheadless.browser

/**
 * Coordinates the required order: retrieve -> preserve original receipt ->
 * interpret inert HTML -> persist a separately identified derived document.
 *
 * The fetch function is injectable so the full pipeline can be tested without
 * live network access. The production caller supplies BrowserHttpClient::get.
 */
internal class GoogleSearchWorkflow(
    private val fetch: (String) -> OriginalResponseReceipt,
    private val localWebStore: LocalWebStore,
    private val adapter: GoogleSearchAdapter = GoogleSearchAdapter()
) {
    data class Outcome(
        val receipt: OriginalResponseReceipt,
        val savedReceipt: LocalWebStore.SavedReceipt,
        val results: List<GoogleSearchAdapter.SearchResult>,
        val generatedHtml: String,
        val savedRepresentation: LocalWebStore.SavedRepresentation
    )

    fun search(query: String): Outcome {
        val requestUri = adapter.searchUri(query)
        val receipt = fetch(requestUri.toASCIIString())

        // Persist the unmodified response entity before parsing or translating it.
        val savedReceipt = localWebStore.saveOriginalReceipt(receipt)

        val isHtml = receipt.contentType
            ?.substringBefore(';')
            ?.trim()
            ?.let { it.equals("text/html", true) || it.equals("application/xhtml+xml", true) }
            ?: false
        val sourceHtml = if (isHtml) receipt.htmlText() else ""
        val results = if (isHtml) adapter.extractResults(sourceHtml) else emptyList()
        val normalizedSource = sourceHtml.lowercase()
        val verificationResponse =
            receipt.finalUrl.contains("/sorry/", ignoreCase = true) ||
                normalizedSource.contains("our systems have detected unusual traffic") ||
                normalizedSource.contains("recaptcha")
        val generatedHtml = adapter.renderResults(
            query = query,
            results = results,
            receiptId = receipt.receiptId,
            responseStatusCode = receipt.statusCode,
            verificationResponse = verificationResponse
        )

        // This is a derived representation, stored separately from the receipt.
        val savedRepresentation = localWebStore.saveRenderedSnapshot(
            receipt.requestUrl,
            generatedHtml
        )
        return Outcome(receipt, savedReceipt, results, generatedHtml, savedRepresentation)
    }
}
