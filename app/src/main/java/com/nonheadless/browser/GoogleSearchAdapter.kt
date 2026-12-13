package com.nonheadless.browser

import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Static, non-executing compatibility adapter for Google Search response HTML.
 *
 * This class only parses source text with Jsoup. It does not evaluate JavaScript,
 * load remote resources, or perform network requests. Networking and immutable
 * receipt capture belong to a separate browser-owned layer.
 */
internal class GoogleSearchAdapter {
    data class SearchResult(val title: String, val destination: String, val context: String)

    fun searchUri(query: String): URI {
        val normalized = query.trim()
        require(normalized.isNotEmpty()) { "Search query must not be empty" }
        val encoded = URLEncoder.encode(normalized, StandardCharsets.UTF_8.name())
        return URI("https://www.google.com/search?q=$encoded")
    }

    /**
     * Extracts only recognizable result anchors from already-received HTML.
     * Script elements are removed as inert data before extraction; nothing is executed.
     */
    fun extractResults(receivedHtml: String): List<SearchResult> {
        if (receivedHtml.isBlank()) return emptyList()
        val document = Jsoup.parse(receivedHtml)
        document.select("script, style, noscript, iframe, object, embed").remove()

        val seen = linkedSetOf<String>()
        val results = mutableListOf<SearchResult>()
        for (anchor in document.select("a:has(h3)")) {
            val heading = anchor.selectFirst("h3") ?: continue
            val destination = normalizeHttpDestination(anchor.attr("href")) ?: continue
            if (!seen.add(destination)) continue
            val title = heading.text().trim()
            if (title.isEmpty()) continue
            val context = anchor.parent()?.text()?.trim().orEmpty()
                .removePrefix(title).trim().take(500)
            results += SearchResult(title, destination, context)
        }
        return results
    }

    /**
     * Produces a browser-owned HTML document. The original response must be
     * preserved separately by the receipt layer before this method is called.
     */
    fun renderResults(
        query: String,
        results: List<SearchResult>,
        receiptId: String? = null,
        responseStatusCode: Int? = null,
        verificationResponse: Boolean = false
    ): String {
        val document = Jsoup.parse("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"></head><body></body></html>")
        document.title("Search results")
        document.head().appendElement("meta")
            .attr("name", "translator-id")
            .attr("content", "google-search-adapter/1")
        if (receiptId != null) {
            document.head().appendElement("meta")
                .attr("name", "source-receipt-id")
                .attr("content", receiptId)
        }
        document.body().appendElement("main").apply {
            appendElement("h1").text("Search results")
            appendElement("form")
                .attr("action", "https://www.google.com/search")
                .attr("method", "get")
                .appendElement("label").attr("for", "q").text("Search terms")
            selectFirst("form")?.appendElement("input")
                ?.attr("id", "q")?.attr("name", "q")?.attr("type", "search")?.attr("value", query)
            selectFirst("form")?.appendElement("button")?.attr("type", "submit")?.text("Search")
            if (receiptId != null) {
                appendElement("p").attr("id", "source-receipt").text("Source receipt: $receiptId")
            }
            if (results.isEmpty()) {
                val message = if (verificationResponse) {
                    "Google returned an automated-traffic verification challenge. This browser will not execute JavaScript or automate CAPTCHA, so it cannot extract results from this response."
                } else {
                    "No recognizable search results were found. The response may be a consent page or Google may have changed its markup."
                }
                appendElement("p").attr("role", "status").text(message)
                if (responseStatusCode != null) {
                    appendElement("p").text("HTTP response status: $responseStatusCode")
                }
            } else {
                val list = appendElement("ol")
                results.forEach { result ->
                    val destination = normalizeHttpDestination(result.destination) ?: return@forEach
                    val item = list.appendElement("li")
                    item.appendElement("h2").appendElement("a")
                        .attr("href", destination).text(result.title)
                    if (result.context.isNotBlank()) item.appendElement("p").text(result.context)
                }
            }
        }
        // Defense in depth: generated pages contain no script elements or inline handlers.
        document.select("script, [onload], [onclick], [onerror], [onmouseover]").remove()
        return document.outerHtml()
    }

    private fun normalizeHttpDestination(raw: String): String? {
        val candidate = when {
            raw.startsWith("/url?") -> {
                val query = URI("https://www.google.com$raw").rawQuery ?: return null
                query.split('&').firstNotNullOfOrNull { pair ->
                    val parts = pair.split('=', limit = 2)
                    if (parts.firstOrNull() == "q" && parts.size == 2) {
                        java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8.name())
                    } else null
                } ?: return null
            }
            else -> raw
        }
        return try {
            val uri = URI(candidate).normalize()
            val scheme = uri.scheme?.lowercase()
            if ((scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) null
            else uri.toASCIIString()
        } catch (_: Exception) {
            null
        }
    }
}
