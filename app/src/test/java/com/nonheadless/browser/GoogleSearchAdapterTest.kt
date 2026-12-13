package com.nonheadless.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleSearchAdapterTest {
    private val adapter = GoogleSearchAdapter()

    @Test
    fun searchUriEncodesQueryAndUsesHttpsGetEndpoint() {
        val uri = adapter.searchUri("cats & dogs")
        assertEquals("https", uri.scheme)
        assertEquals("www.google.com", uri.host)
        assertEquals("/search", uri.path)
        assertEquals("q=cats+%26+dogs", uri.rawQuery)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptySearchQuery() {
        adapter.searchUri("  ")
    }

    @Test
    fun extractsOnlyHttpResultsAndDeduplicates() {
        val html = """
            <html><body>
              <script>document.body.innerHTML = 'must never run';</script>
              <a href="https://example.org/a"><h3>Example A</h3></a>
              <a href="https://example.org/a"><h3>Duplicate</h3></a>
              <a href="javascript:alert(1)"><h3>Unsafe</h3></a>
              <a href="file:///etc/passwd"><h3>Local file</h3></a>
              <a href="https://example.net/b"><h3>Example B</h3></a>
            </body></html>
        """.trimIndent()

        val results = adapter.extractResults(html)
        assertEquals(2, results.size)
        assertEquals("Example A", results[0].title)
        assertEquals("https://example.org/a", results[0].destination)
        assertEquals("Example B", results[1].title)
    }

    @Test
    fun rendersEscapedHtmlWithoutScriptsOrEventHandlers() {
        val output = adapter.renderResults(
            "<cats>",
            listOf(GoogleSearchAdapter.SearchResult(
                title = "<img src=x onerror=alert(1)>",
                destination = "https://example.org/?a=1&b=2",
                context = "A & B"
            )),
            receiptId = "receipt-123"
        )
        val parsed = org.jsoup.Jsoup.parse(output)
        assertEquals("<cats>", parsed.selectFirst("input[name=q]")?.attr("value"))
        assertEquals("https://www.google.com/search", parsed.selectFirst("form")?.attr("action"))
        assertEquals("get", parsed.selectFirst("form")?.attr("method"))
        assertEquals("search", parsed.selectFirst("input[name=q]")?.attr("type"))
        assertEquals("<img src=x onerror=alert(1)>", parsed.selectFirst("a")?.text())
        assertTrue(parsed.select("img").isEmpty())
        assertTrue(parsed.text().contains("receipt-123"))
        assertTrue(parsed.select("script").isEmpty())
        assertTrue(parsed.select("[onerror], [onclick], [onload]").isEmpty())
        assertEquals("https://example.org/?a=1&b=2", parsed.selectFirst("a")?.attr("href"))
        assertFalse(output.contains("<img src=x"))
    }

    @Test
    fun unknownResponseProducesHonestEmptyState() {
        val output = adapter.renderResults("query", emptyList())
        assertTrue(org.jsoup.Jsoup.parse(output).text().contains("No recognizable search results"))
    }

    @Test
    fun reportsGoogleVerificationChallengeWithoutExecutingIt() {
        val output = adapter.renderResults(
            query = "test",
            results = emptyList(),
            receiptId = "verification-receipt",
            responseStatusCode = 200,
            verificationResponse = true
        )
        val parsed = org.jsoup.Jsoup.parse(output)
        assertTrue(parsed.text().contains("automated-traffic verification challenge"))
        assertTrue(parsed.text().contains("will not execute JavaScript"))
        assertTrue(parsed.text().contains("HTTP response status: 200"))
        assertTrue(parsed.select("script, iframe, [onload], [onclick]").isEmpty())
    }

    @Test
    fun rejectsNonHttpSchemesAndMalformedUris() {
        val html = """
            <a href="javascript:alert(1)"><h3>bad</h3></a>
            <a href="data:text/html,hello"><h3>bad data</h3></a>
            <a href="https://"><h3>bad host</h3></a>
            <a href="https://valid.example/path"><h3>valid</h3></a>
        """.trimIndent()
        assertEquals(listOf("https://valid.example/path"), adapter.extractResults(html).map { it.destination })
    }
}
