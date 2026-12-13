package com.nonheadless.browser

import android.webkit.WebResourceResponse
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.Base64

/**
 * HTML-native persistence for the browser's own local web.
 *
 * Persists immutable original HTTP resource receipts and derived rendered representations
 * as HTML documents. Original entity bytes are stored in base64 form inside receipt HTML;
 * derived HTML revisions remain separately identified. No database is introduced.
 */
internal class LocalWebStore(private val root: File) {
    data class SavedRepresentation(
        val siteId: String,
        val documentId: String,
        val revisionId: String,
        val file: File,
        val sha256: String
    )

    data class SavedReceipt(val siteId: String, val receiptId: String, val file: File, val sha256: String)

    /**
     * Stores the original HTTP entity bytes inside an HTML receipt document.
     * The body is base64-encoded so it can be reconstructed byte-for-byte; it is
     * not parsed, normalized, or overwritten by derived HTML representations.
     */
    @Synchronized
    fun saveOriginalReceipt(receipt: OriginalResponseReceipt): SavedReceipt {
        require(receipt.receiptId.matches(Regex("[A-Za-z0-9-]{1,80}"))) {
            "Receipt ID contains characters that are not valid for a local HTML record name"
        }
        val source = normalizeHttpUrl(receipt.requestUrl)
        val host = URI(source).host.lowercase()
        val sitesDir = File(root, "sites").apply { mkdirs() }
        val siteDir = findSite(sitesDir, host)
            ?: File(sitesDir, "site-${UUID.randomUUID()}").apply { mkdirs() }
        val siteIndex = File(siteDir, "index.html")
        val siteId = readMeta(siteIndex, "local-site-id") ?: UUID.randomUUID().toString()
        val receiptsDir = File(siteDir, "receipts").apply { mkdirs() }
        val receiptFile = File(receiptsDir, "${receipt.receiptId}.html")
        check(!receiptFile.exists()) { "Original receipts are immutable and cannot be replaced" }

        val doc = htmlDocument("Original resource receipt — ${receipt.receiptId}")
        putMeta(doc, "local-record-kind", "original-http-resource-receipt")
        putMeta(doc, "local-site-id", siteId)
        putMeta(doc, "local-receipt-id", receipt.receiptId)
        putMeta(doc, "local-request-url", receipt.requestUrl)
        putMeta(doc, "local-final-url", receipt.finalUrl)
        putMeta(doc, "local-response-sha256", receipt.sha256)
        putMeta(doc, "local-response-byte-count", receipt.byteCount.toString())
        doc.body().appendElement("h1").text("Original resource receipt")
        val details = doc.body().appendElement("dl")
        fun detail(label: String, value: String) {
            details.appendElement("dt").text(label)
            details.appendElement("dd").text(value)
        }
        detail("Receipt ID", receipt.receiptId)
        detail("Request method", receipt.requestMethod)
        detail("Request URL", receipt.requestUrl)
        detail("Final URL", receipt.finalUrl)
        detail("HTTP status", receipt.statusCode.toString())
        detail("Content type", receipt.contentType ?: "Not supplied")
        doc.body().appendElement("h2").text("Request headers")
        appendHeaders(doc.body(), receipt.requestHeaders)
        detail("Requested at", receipt.requestedAt)
        detail("Received at", receipt.receivedAt)
        detail("Entity byte count", receipt.byteCount.toString())
        detail("SHA-256", receipt.sha256)

        doc.body().appendElement("h2").text("Redirect history")
        val redirects = doc.body().appendElement("ol").attr("id", "redirect-history")
        receipt.redirects.forEach { hop ->
            val item = redirects.appendElement("li")
            item.appendElement("p").text("${hop.statusCode}: ${hop.fromUrl} → ${hop.toUrl}")
            item.appendElement("p").text("Received: ${hop.receivedAt}")
            appendHeaders(item, hop.responseHeaders)
        }
        doc.body().appendElement("h2").text("Final response headers")
        appendHeaders(doc.body(), receipt.responseHeaders)
        doc.body().appendElement("h2").text("Original response entity bytes")
        doc.body().appendElement("pre")
            .attr("id", "original-response-body")
            .attr("data-encoding", "base64")
            .text(Base64.getEncoder().encodeToString(receipt.responseBytes))

        atomicWrite(receiptFile, doc.outerHtml())
        writeReceiptIndex(File(receiptsDir, "index.html"), receiptsDir)
        writeSiteIndex(siteIndex, host, siteId, File(siteDir, "documents"))
        writeRootIndex(sitesDir)
        return SavedReceipt(siteId, receipt.receiptId, receiptFile, receipt.sha256)
    }

    @Synchronized
    fun saveRenderedSnapshot(sourceUrl: String, renderedHtml: String): SavedRepresentation {
        require(renderedHtml.isNotBlank()) { "Cannot save an empty rendered document" }
        val source = normalizeHttpUrl(sourceUrl)
        val host = URI(source).host.lowercase()
        val sitesDir = File(root, "sites").apply { mkdirs() }

        val siteDir = findSite(sitesDir, host) ?: File(sitesDir, "site-${UUID.randomUUID()}").apply { mkdirs() }
        val siteIndex = File(siteDir, "index.html")
        val siteId = readMeta(siteIndex, "local-site-id") ?: UUID.randomUUID().toString()

        val docsDir = File(siteDir, "documents").apply { mkdirs() }
        val documentDir = findDocument(docsDir, source)
            ?: File(docsDir, "document-${UUID.randomUUID()}").apply { mkdirs() }
        val documentIndex = File(documentDir, "index.html")
        val documentId = readMeta(documentIndex, "local-document-id") ?: UUID.randomUUID().toString()
        val revisionId = UUID.randomUUID().toString()
        val createdAt = Instant.now().toString()
        val snapshotBytes = renderedHtml.toByteArray(Charsets.UTF_8)
        val digest = sha256(snapshotBytes)

        val revision = Jsoup.parse(renderedHtml, source)
        revision.outputSettings().prettyPrint(true)
        putMeta(revision, "local-representation-kind", "rendered-dom-snapshot")
        putMeta(revision, "local-site-id", siteId)
        putMeta(revision, "local-document-id", documentId)
        putMeta(revision, "local-revision-id", revisionId)
        putMeta(revision, "local-source-url", source)
        putMeta(revision, "local-representation-created-at", createdAt)
        putMeta(revision, "local-representation-sha256", digest)
        putMeta(revision, "local-receipt-status", "not-an-original-http-receipt")
        val provenance = revision.body().appendElement("section")
            .attr("id", "local-representation-provenance")
            .attr("data-record-kind", "rendered-dom-snapshot")
        provenance.appendElement("h2").text("Local representation record")
        provenance.appendElement("dl").apply {
            appendElement("dt").text("Source URL")
            appendElement("dd").text(source)
            appendElement("dt").text("Representation")
            appendElement("dd").text("Rendered DOM snapshot extracted from WebView")
            appendElement("dt").text("Generated")
            appendElement("dd").text(createdAt)
            appendElement("dt").text("SHA-256 of captured rendered HTML before local metadata")
            appendElement("dd").text(digest)
            appendElement("dt").text("Original HTTP receipt")
            appendElement("dd").text("Not captured by this operation; response body and response headers are not represented as received.")
        }

        val revisionsDir = File(documentDir, "revisions").apply { mkdirs() }
        val revisionFile = File(revisionsDir, "$revisionId.html")
        atomicWrite(revisionFile, revision.outerHtml())

        writeDocumentIndex(documentIndex, source, documentId, revisionId, revisionsDir)
        writeSiteIndex(siteIndex, host, siteId, docsDir)
        writeRootIndex(sitesDir)
        return SavedRepresentation(siteId, documentId, revisionId, revisionFile, digest)
    }

    /** Serves only HTML files contained beneath this local-web root for the reserved local origin. */
    fun interceptLocalRequest(path: String): WebResourceResponse? {
        val decoded = try { java.net.URLDecoder.decode(path.ifBlank { "/index.html" }, "UTF-8") }
        catch (_: Exception) { return null }
        if (decoded.split('/').any { it == ".." } || decoded.contains('\\')) return null
        val relative = decoded.removePrefix("/").ifBlank { "index.html" }
        val base = root.canonicalFile
        val target = File(base, relative).canonicalFile
        if (!target.path.startsWith(base.path + File.separator)) return null
        if (relative == "index.html" && !target.exists()) {
            val sitesDir = File(root, "sites").apply { mkdirs() }
            writeRootIndex(sitesDir)
        }
        if (!target.isFile) return null
        if (!target.name.endsWith(".html", ignoreCase = true)) return null
        return try { WebResourceResponse("text/html", "UTF-8", target.inputStream()) }
        catch (_: Exception) { null }
    }

    private fun findSite(sitesDir: File, host: String): File? = sitesDir.listFiles()
        ?.filter { it.isDirectory && it.name.startsWith("site-") }
        ?.firstOrNull { readMeta(File(it, "index.html"), "remote-site-host") == host }

    private fun findDocument(docsDir: File, source: String): File? = docsDir.listFiles()
        ?.filter { it.isDirectory && it.name.startsWith("document-") }
        ?.firstOrNull { readMeta(File(it, "index.html"), "local-source-url") == source }

    private fun writeRootIndex(sitesDir: File) {
        val doc = htmlDocument("Local Web")
        doc.body().appendElement("h1").text("Local Web")
        doc.body().appendElement("p").text("Browser-owned HTML records. Only saved representations appear here.")
        val list = doc.body().appendElement("ul")
        sitesDir.listFiles()?.filter { it.isDirectory && it.name.startsWith("site-") }?.sortedBy { it.name }?.forEach { site ->
            val host = readMeta(File(site, "index.html"), "remote-site-host") ?: return@forEach
            list.appendElement("li").appendElement("a")
                .attr("href", "sites/${site.name}/index.html").text(host)
        }
        atomicWrite(File(root, "index.html"), doc.outerHtml())
    }

    private fun writeSiteIndex(file: File, host: String, siteId: String, docsDir: File) {
        val doc = htmlDocument("Local site — $host")
        putMeta(doc, "local-site-id", siteId)
        putMeta(doc, "remote-site-host", host)
        doc.body().appendElement("nav").appendElement("a").attr("href", "../../index.html").text("All local sites")
        doc.body().appendElement("h1").text(host)
        doc.body().appendElement("p").text("Canonical local HTML entry point for this domain.")
        val list = doc.body().appendElement("ul")
        docsDir.listFiles()?.filter { it.isDirectory && it.name.startsWith("document-") }?.sortedBy { it.name }?.forEach { dir ->
            val index = File(dir, "index.html")
            val source = readMeta(index, "local-source-url") ?: return@forEach
            val title = readMeta(index, "local-document-title") ?: source
            list.appendElement("li").appendElement("a")
                .attr("href", "documents/${dir.name}/index.html").text(title)
            list.appendElement("p").text(source)
        }
        val receiptsIndex = File(file.parentFile, "receipts/index.html")
        if (receiptsIndex.isFile) {
            doc.body().appendElement("h2").text("Original resource receipts")
            doc.body().appendElement("p").appendElement("a")
                .attr("href", "receipts/index.html").text("Browse original resource receipts")
        }
        atomicWrite(file, doc.outerHtml())
    }

    private fun writeReceiptIndex(file: File, receiptsDir: File) {
        val doc = htmlDocument("Original resource receipts")
        doc.body().appendElement("nav").appendElement("a")
            .attr("href", "../index.html").text("Domain home")
        doc.body().appendElement("h1").text("Original resource receipts")
        val list = doc.body().appendElement("ol")
        receiptsDir.listFiles()?.filter { it.isFile && it.extension == "html" && it.name != "index.html" }
            ?.sortedBy { it.name }?.forEach { receipt ->
                val receiptDoc = Jsoup.parse(receipt, "UTF-8")
                val title = receiptDoc.title().ifBlank { receipt.nameWithoutExtension }
                list.appendElement("li").appendElement("a")
                    .attr("href", receipt.name).text(title)
            }
        atomicWrite(file, doc.outerHtml())
    }

    private fun appendHeaders(parent: org.jsoup.nodes.Element, headers: Map<String, List<String>>) {
        val list = parent.appendElement("ul").attr("class", "http-headers")
        headers.toSortedMap(String.CASE_INSENSITIVE_ORDER).forEach { (name, values) ->
            values.forEach { value ->
                list.appendElement("li").text("$name: $value")
            }
        }
    }

    private fun writeDocumentIndex(file: File, source: String, documentId: String, currentRevision: String, revisionsDir: File) {
        val doc = htmlDocument("Local document")
        putMeta(doc, "local-document-id", documentId)
        putMeta(doc, "local-source-url", source)
        putMeta(doc, "local-document-title", source)
        doc.body().appendElement("nav").appendElement("a").attr("href", "../../index.html").text("Domain home")
        doc.body().appendElement("h1").text(source)
        doc.body().appendElement("p").text("Persistent local document identity: $documentId")
        doc.body().appendElement("p").text("Remote URL is source metadata, not the local identity.")
        doc.body().appendElement("h2").text("Representations and revisions")
        val list = doc.body().appendElement("ol")
        revisionsDir.listFiles()?.filter { it.isFile && it.extension == "html" }?.sortedBy { it.name }?.forEach { revision ->
            val id = revision.nameWithoutExtension
            list.appendElement("li").appendElement("a").attr("href", "revisions/${revision.name}")
                .text(if (id == currentRevision) "Current representation — $id" else "Earlier representation — $id")
        }
        atomicWrite(file, doc.outerHtml())
    }

    private fun htmlDocument(title: String): Document =
        Jsoup.parse("<!doctype html><html><head><meta charset=\"utf-8\"><title></title></head><body></body></html>").also {
            it.title(title)
            it.outputSettings().prettyPrint(true)
        }

    private fun putMeta(doc: Document, name: String, value: String) {
        doc.head().select("meta[name=\"$name\"]").remove()
        doc.head().appendElement("meta").attr("name", name).attr("content", value)
    }

    private fun readMeta(file: File, name: String): String? {
        if (!file.isFile) return null
        return try {
            Jsoup.parse(file, "UTF-8").selectFirst("meta[name=\"$name\"]")?.attr("content")?.takeIf { it.isNotBlank() }
        } catch (_: Exception) { null }
    }

    private fun normalizeHttpUrl(value: String): String {
        val uri = URI(value.trim()).normalize()
        require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) { "Only HTTP(S) source URLs can be saved" }
        require(!uri.host.isNullOrBlank()) { "Source URL has no valid host" }
        return URI(uri.scheme.lowercase(), null, uri.host.lowercase(), uri.port, uri.path.ifBlank { "/" }, uri.query, null).toASCIIString()
    }

    private fun atomicWrite(target: File, content: String) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(content, Charsets.UTF_8)
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
