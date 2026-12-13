package com.nonheadless.browser

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class GoogleSearchWorkflowTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun savesOriginalBeforeProducingDistinctInertHtmlRepresentation() {
        val source = """
            <!doctype html><html><body>
              <script>document.body.innerHTML = 'never execute';</script>
              <a href="https://result.example/page"><h3>Result title</h3></a>
            </body></html>
        """.trimIndent().toByteArray()
        val receipt = OriginalResponseReceipt(
            receiptId = "google-source-001",
            requestUrl = "https://www.google.com/search?q=example",
            finalUrl = "https://www.google.com/search?q=example",
            requestMethod = "GET",
            requestedAt = "2026-12-13T10:00:00Z",
            receivedAt = "2026-12-13T10:00:01Z",
            statusCode = 200,
            requestHeaders = mapOf("Accept" to listOf("text/html")),
            responseHeaders = mapOf("Content-Type" to listOf("text/html; charset=UTF-8")),
            contentType = "text/html; charset=UTF-8",
            redirects = emptyList(),
            responseBytes = source
        )
        val workflow = GoogleSearchWorkflow(
            fetch = { url ->
                assertEquals("https://www.google.com/search?q=example", url)
                receipt
            },
            localWebStore = LocalWebStore(temporaryFolder.root)
        )

        val outcome = workflow.search("example")
        val storedReceipt = Jsoup.parse(outcome.savedReceipt.file, "UTF-8")
        val preserved = Base64.getDecoder().decode(storedReceipt.selectFirst("#original-response-body")!!.text())
        val derived = Jsoup.parse(outcome.savedRepresentation.file, "UTF-8")

        assertEquals(source.toList(), preserved.toList())
        assertEquals(1, outcome.results.size)
        assertEquals("Result title", outcome.results.single().title)
        assertTrue(derived.selectFirst("meta[name=source-receipt-id]")!!.attr("content") == receipt.receiptId)
        assertEquals("google-search-adapter/1", derived.selectFirst("meta[name=translator-id]")!!.attr("content"))
        assertTrue(derived.select("a").any { it.attr("href") == "https://result.example/page" })
        assertTrue(derived.select("script, [onload], [onclick], [onerror]").isEmpty())
        assertFalse(derived.html().contains("document.body.innerHTML"))
    }

    @Test
    fun nonHtmlResponseIsPreservedButNotPassedToHtmlParser() {
        val source = byteArrayOf(0, 1, 2, 3)
        val receipt = OriginalResponseReceipt(
            receiptId = "non-html-001",
            requestUrl = "https://www.google.com/search?q=bytes",
            finalUrl = "https://www.google.com/search?q=bytes",
            requestMethod = "GET",
            requestedAt = "2026-12-13T10:00:00Z",
            receivedAt = "2026-12-13T10:00:01Z",
            statusCode = 200,
            requestHeaders = emptyMap(),
            responseHeaders = mapOf("Content-Type" to listOf("application/octet-stream")),
            contentType = "application/octet-stream",
            redirects = emptyList(),
            responseBytes = source
        )
        val workflow = GoogleSearchWorkflow(
            fetch = { receipt },
            localWebStore = LocalWebStore(temporaryFolder.root)
        )
        val outcome = workflow.search("bytes")
        val storedReceipt = Jsoup.parse(outcome.savedReceipt.file, "UTF-8")
        val preserved = Base64.getDecoder().decode(storedReceipt.selectFirst("#original-response-body")!!.text())

        assertEquals(source.toList(), preserved.toList())
        assertTrue(outcome.results.isEmpty())
        assertTrue(Jsoup.parse(outcome.generatedHtml).text().contains("No recognizable search results"))
    }
}
