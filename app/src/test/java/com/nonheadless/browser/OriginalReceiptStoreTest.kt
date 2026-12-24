package com.nonheadless.browser

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class OriginalReceiptStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun storesOriginalBytesAndMetadataInsideAnHtmlReceipt() {
        val bytes = byteArrayOf(0, 1, 2, 10, 13, 65, 66, 67, -1)
        val receipt = OriginalResponseReceipt(
            receiptId = "receipt-test-001",
            requestUrl = "https://example.org/path",
            finalUrl = "https://example.org/path",
            requestMethod = "GET",
            requestedAt = "2026-12-13T10:00:00Z",
            receivedAt = "2026-12-13T10:00:01Z",
            statusCode = 200,
            requestHeaders = mapOf("Accept" to listOf("text/html")),
            responseHeaders = mapOf("Content-Type" to listOf("text/html")),
            contentType = "text/html",
            redirects = emptyList(),
            responseBytes = bytes
        )

        val saved = LocalWebStore(temporaryFolder.root).saveOriginalReceipt(receipt)
        val document = Jsoup.parse(saved.file, "UTF-8")
        val stored = Base64.getDecoder().decode(document.selectFirst("#original-response-body")!!.text())

        assertEquals(bytes.toList(), stored.toList())
        assertEquals(receipt.sha256, saved.sha256)
        assertEquals("original-http-resource-receipt", document.selectFirst("meta[name=local-record-kind]")!!.attr("content"))
        assertTrue(document.text().contains("https://example.org/path"))
        assertTrue(document.text().contains("Content-Type: text/html"))
        assertTrue(java.io.File(saved.file.parentFile, "index.html").isFile)
    }

    @Test(expected = IllegalStateException::class)
    fun refusesToOverwriteAnExistingReceipt() {
        val receipt = OriginalResponseReceipt(
            receiptId = "immutable-id",
            requestUrl = "https://example.org/",
            finalUrl = "https://example.org/",
            requestMethod = "GET",
            requestedAt = "2026-12-13T10:00:00Z",
            receivedAt = "2026-12-13T10:00:01Z",
            statusCode = 200,
            requestHeaders = emptyMap(),
            responseHeaders = emptyMap(),
            contentType = "text/html",
            redirects = emptyList(),
            responseBytes = "original".toByteArray()
        )
        val store = LocalWebStore(temporaryFolder.root)
        store.saveOriginalReceipt(receipt)
        store.saveOriginalReceipt(receipt)
    }
}
