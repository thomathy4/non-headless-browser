package com.nonheadless.browser

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.Collections

/**
 * Browser-owned, GET-only HTTP retrieval.
 *
 * Redirects are handled manually so every destination is validated before a new
 * connection is opened. The response entity bytes exposed by HttpURLConnection
 * are preserved before any HTML parsing or rescripting.
 */
internal class BrowserHttpClient(
    private val connectionFactory: (URL) -> HttpURLConnection = {
        it.openConnection() as HttpURLConnection
    },
    private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
    private val maxResponseBytes: Long = DEFAULT_MAX_RESPONSE_BYTES,
    private val connectTimeoutMillis: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMillis: Int = DEFAULT_READ_TIMEOUT_MS,
    private val userAgent: String = DEFAULT_USER_AGENT
) {
    init {
        require(maxRedirects >= 0)
        require(maxResponseBytes > 0)
        require(connectTimeoutMillis > 0 && readTimeoutMillis > 0)
    }

    @Throws(IOException::class)
    fun get(rawUrl: String): OriginalResponseReceipt {
        val initialUri = validateHttpUri(URI(rawUrl.trim()))
        var current = initialUri
        val requestedAt = Instant.now()
        val visited = linkedSetOf(current.toASCIIString())
        val redirectHistory = mutableListOf<RedirectRecord>()

        while (true) {
            val connection = connectionFactory(current.toURL())
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = connectTimeoutMillis
                connection.readTimeout = readTimeoutMillis
                connection.requestMethod = "GET"
                connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                // Ask for identity encoding so the captured entity is not silently
                // transformed by transparent gzip handling in the HTTP stack.
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", userAgent)
                val requestHeaders = mapOf(
                    "Accept" to listOf("text/html,application/xhtml+xml,*/*;q=0.8"),
                    "Accept-Encoding" to listOf("identity"),
                    "User-Agent" to listOf(userAgent)
                )

                val status = connection.responseCode
                val headers = responseHeaders(connection)
                val location = headerValue(headers, "location")

                if (status in REDIRECT_CODES && location != null) {
                    if (redirectHistory.size >= maxRedirects) {
                        throw IOException("Redirect limit exceeded ($maxRedirects)")
                    }
                    val target = validateHttpUri(current.resolve(location), current)
                    val targetText = target.toASCIIString()
                    if (!visited.add(targetText)) {
                        throw IOException("Redirect loop detected at $targetText")
                    }
                    redirectHistory += RedirectRecord(
                        fromUrl = current.toASCIIString(),
                        toUrl = targetText,
                        statusCode = status,
                        responseHeaders = headers,
                        receivedAt = Instant.now().toString()
                    )
                    current = target
                    continue
                }

                val body = readBoundedBody(connection, status)
                val receivedAt = Instant.now()
                val contentType = headerValue(headers, "content-type")
                return OriginalResponseReceipt(
                    receiptId = UUID.randomUUID().toString(),
                    requestUrl = initialUri.toASCIIString(),
                    finalUrl = current.toASCIIString(),
                    requestMethod = "GET",
                    requestedAt = requestedAt.toString(),
                    receivedAt = receivedAt.toString(),
                    statusCode = status,
                    requestHeaders = requestHeaders,
                    responseHeaders = headers,
                    contentType = contentType,
                    redirects = redirectHistory.toList(),
                    responseBytes = body
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun readBoundedBody(connection: HttpURLConnection, status: Int): ByteArray {
        val declaredLength = connection.getHeaderField("Content-Length")?.toLongOrNull()
        if (declaredLength != null && declaredLength > maxResponseBytes) {
            throw IOException("Response exceeds configured limit of $maxResponseBytes bytes")
        }
        val input = if (status >= 400) connection.errorStream else {
            try { connection.inputStream } catch (_: IOException) { connection.errorStream }
        } ?: return ByteArray(0)

        input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxResponseBytes) {
                    throw IOException("Response exceeds configured limit of $maxResponseBytes bytes")
                }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }

    private fun responseHeaders(connection: HttpURLConnection): Map<String, List<String>> =
        connection.headerFields.entries.mapNotNull { entry ->
            val name = entry.key ?: return@mapNotNull null
            name to entry.value.orEmpty().toList()
        }.toMap()

    private fun headerValue(headers: Map<String, List<String>>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value?.firstOrNull()

    companion object {
        const val DEFAULT_MAX_REDIRECTS = 8
        const val DEFAULT_MAX_RESPONSE_BYTES = 8L * 1024L * 1024L
        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
        const val DEFAULT_READ_TIMEOUT_MS = 20_000
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        internal fun validateHttpUri(uri: URI, previous: URI? = null): URI {
            val normalized = uri.normalize()
            val scheme = normalized.scheme?.lowercase()
            require(scheme == "http" || scheme == "https") { "Only HTTP(S) URLs are permitted" }
            require(normalized.rawUserInfo == null) { "URLs containing user information are not permitted" }
            require(!normalized.host.isNullOrBlank()) { "URL must contain a valid host" }
            require(normalized.port == -1 || normalized.port in 1..65535) { "URL port is invalid" }
            if (previous?.scheme.equals("https", ignoreCase = true) && scheme == "http") {
                throw IOException("HTTPS-to-HTTP redirect downgrade blocked")
            }
            val authority = normalized.rawAuthority
                ?: throw IllegalArgumentException("URL must contain a valid authority")
            val path = normalized.rawPath.ifBlank { "/" }
            val query = normalized.rawQuery?.let { "?$it" }.orEmpty()
            return URI("$scheme://$authority$path$query")
        }
    }
}

internal data class RedirectRecord(
    val fromUrl: String,
    val toUrl: String,
    val statusCode: Int,
    val responseHeaders: Map<String, List<String>>,
    val receivedAt: String
)

/**
 * Immutable receipt value. responseBytes returns a defensive copy so downstream
 * parsing cannot mutate the captured original entity.
 */
internal class OriginalResponseReceipt(
    val receiptId: String,
    val requestUrl: String,
    val finalUrl: String,
    val requestMethod: String,
    val requestedAt: String,
    val receivedAt: String,
    val statusCode: Int,
    requestHeaders: Map<String, List<String>>,
    responseHeaders: Map<String, List<String>>,
    val contentType: String?,
    redirects: List<RedirectRecord>,
    responseBytes: ByteArray
) {
    val requestHeaders: Map<String, List<String>> = immutableHeaders(requestHeaders)
    val responseHeaders: Map<String, List<String>> = immutableHeaders(responseHeaders)
    val redirects: List<RedirectRecord> = Collections.unmodifiableList(
        redirects.map { it.copy(responseHeaders = immutableHeaders(it.responseHeaders)) }
    )
    private val storedBytes = responseBytes.copyOf()
    val responseBytes: ByteArray get() = storedBytes.copyOf()
    val byteCount: Int get() = storedBytes.size
    val sha256: String = MessageDigest.getInstance("SHA-256")
        .digest(storedBytes).joinToString("") { "%02x".format(it) }

    fun htmlText(): String {
        val charsetName = contentType
            ?.split(';')
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim('"', '\'')
        val charset = try {
            if (charsetName.isNullOrBlank()) StandardCharsets.UTF_8 else Charset.forName(charsetName)
        } catch (_: Exception) {
            StandardCharsets.UTF_8
        }
        return String(storedBytes, charset)
    }
}


private fun immutableHeaders(source: Map<String, List<String>>): Map<String, List<String>> {
    val copied = source.mapValues { (_, values) ->
        Collections.unmodifiableList(values.toList())
    }
    return Collections.unmodifiableMap(copied)
}
