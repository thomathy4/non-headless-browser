package com.nonheadless.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class BrowserHttpClientTest {
    @Test
    fun followsAndRecordsValidatedRedirectBeforeCapturingFinalBytes() {
        val connections = mutableListOf<FakeConnection>()
        val client = BrowserHttpClient(
            connectionFactory = { url ->
                val connection = when (url.host) {
                    "start.example" -> FakeConnection(url, 302, mapOf("Location" to listOf("https://final.example/page")), ByteArray(0))
                    else -> FakeConnection(url, 200, mapOf("Content-Type" to listOf("text/html; charset=UTF-8")), "<h1>ok</h1>".toByteArray())
                }
                connections += connection
                connection
            }
        )

        val receipt = client.get("https://start.example/")
        assertEquals(2, connections.size)
        assertTrue(connections.all { it.disconnected })
        assertEquals(1, receipt.redirects.size)
        assertEquals(302, receipt.redirects.single().statusCode)
        assertEquals("https://final.example/page", receipt.finalUrl)
        assertEquals("<h1>ok</h1>", receipt.htmlText())
        assertEquals(receipt.byteCount, receipt.responseBytes.size)
        assertEquals(64, receipt.sha256.length)
    }

    @Test
    fun rejectsJavascriptRedirectBeforeOpeningIt() {
        var opened = 0
        val client = BrowserHttpClient(connectionFactory = { url ->
            opened++
            FakeConnection(url, 302, mapOf("Location" to listOf("javascript:alert(1)")), ByteArray(0))
        })
        assertThrows(IllegalArgumentException::class.java) { client.get("https://start.example/") }
        assertEquals(1, opened)
    }

    @Test
    fun blocksHttpsDowngradeRedirect() {
        val client = BrowserHttpClient(connectionFactory = { url ->
            FakeConnection(url, 302, mapOf("Location" to listOf("http://insecure.example/")), ByteArray(0))
        })
        assertThrows(IOException::class.java) { client.get("https://secure.example/") }
    }

    @Test
    fun detectsRedirectLoop() {
        val client = BrowserHttpClient(connectionFactory = { url ->
            FakeConnection(url, 302, mapOf("Location" to listOf(url.toString())), ByteArray(0))
        })
        assertThrows(IOException::class.java) { client.get("https://loop.example/") }
    }

    @Test
    fun enforcesResponseByteLimitEvenWithoutContentLength() {
        val client = BrowserHttpClient(
            connectionFactory = { url -> FakeConnection(url, 200, emptyMap(), ByteArray(20)) },
            maxResponseBytes = 10
        )
        assertThrows(IOException::class.java) { client.get("https://large.example/") }
    }

    @Test
    fun rejectsCredentialsAndNonHttpSchemes() {
        assertThrows(IllegalArgumentException::class.java) {
            BrowserHttpClient.validateHttpUri(URL("https://user:pass@example.org/").toURI())
        }
        assertThrows(IllegalArgumentException::class.java) {
            BrowserHttpClient.validateHttpUri(URL("file:///tmp/a").toURI())
        }
    }

    @Test
    fun receiptReturnsDefensiveCopiesOfOriginalBytesAndHeaders() {
        val original = "source".toByteArray()
        val mutableHeaders = mutableMapOf("X-Test" to mutableListOf("one"))
        val receipt = OriginalResponseReceipt(
            receiptId = "r1",
            requestUrl = "https://example.org/",
            finalUrl = "https://example.org/",
            requestMethod = "GET",
            requestedAt = "2026-12-13T00:00:00Z",
            receivedAt = "2026-12-13T00:00:01Z",
            statusCode = 200,
            requestHeaders = mutableHeaders,
            responseHeaders = emptyMap(),
            contentType = "text/html",
            redirects = emptyList(),
            responseBytes = original
        )
        original[0] = 0
        mutableHeaders["X-Test"]!!.add("two")
        val exposed = receipt.responseBytes
        exposed[0] = 0
        assertEquals("source", String(receipt.responseBytes))
        assertEquals(listOf("one"), receipt.requestHeaders["X-Test"])
        assertFalse(receipt.sha256.isBlank())
    }

    private class FakeConnection(
        url: URL,
        private val status: Int,
        private val headers: Map<String, List<String>>,
        private val body: ByteArray
    ) : HttpURLConnection(url) {
        var disconnected = false
        override fun connect() {}
        override fun disconnect() { disconnected = true }
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = status
        override fun getHeaderFields(): Map<String, List<String>> = headers
        override fun getHeaderField(name: String?): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
        override fun getInputStream() = ByteArrayInputStream(body)
        override fun getErrorStream() = if (status >= 400) ByteArrayInputStream(body) else null
    }
}
