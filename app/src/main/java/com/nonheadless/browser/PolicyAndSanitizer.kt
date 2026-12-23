package com.nonheadless.browser

import org.jsoup.Jsoup
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

class BrowserPolicyException(message: String) : Exception(message)

object PolicyAndSanitizer {

    private val scriptSchemeRegex = Regex("^(?:javascript:|vbscript:|data:text/html)", RegexOption.IGNORE_CASE)

    fun extractValidatedHost(rawUrl: String): String {
        val uri = try {
            URI(rawUrl.trim())
        } catch (e: Exception) {
            throw BrowserPolicyException("Malformed URL")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            throw BrowserPolicyException("Only absolute http:// or https:// URLs are allowed")
        }
        if (!uri.userInfo.isNullOrEmpty()) {
            throw BrowserPolicyException("URLs containing credentials are not allowed")
        }
        val port = uri.port
        if (port != -1 && port != 80 && port != 443) {
            throw BrowserPolicyException("Only default HTTP/HTTPS ports (80/443) are allowed")
        }
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')
        if (host.isNullOrEmpty()) {
            throw BrowserPolicyException("URL must contain a valid hostname")
        }
        if (host == "localhost" || host == "localhost.localdomain" || host.endsWith(".local")) {
            throw BrowserPolicyException("Localhost or .local destinations are not allowed")
        }
        return host
    }

    fun assertPublicHost(hostname: String) {
        val addresses = try {
            InetAddress.getAllByName(hostname)
        } catch (e: Exception) {
            throw BrowserPolicyException("Could not resolve host: $hostname")
        }
        if (addresses.isEmpty()) {
            throw BrowserPolicyException("Host resolved to zero addresses")
        }
        for (addr in addresses) {
            if (isNonPublicAddress(addr)) {
                throw BrowserPolicyException("Private, loopback, link-local, or reserved IP destinations are blocked")
            }
        }
    }

    private fun isNonPublicAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress ||
            addr.isLinkLocalAddress || addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        if (addr is Inet4Address && bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // 100.64.0.0/10 Carrier-Grade NAT
            if (b0 == 100 && (b1 in 64..127)) return true
            // 198.18.0.0/15 Benchmarking
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true
        }
        if (addr is Inet6Address && bytes.size == 16) {
            val first = bytes[0].toInt() and 0xFF
            // fc00::/7 Unique local IPv6
            if ((first and 0xFE) == 0xFC) return true
        }
        return false
    }

    fun isSameHost(candidateUrl: String, requestedHost: String, allowSubdomains: Boolean): Boolean {
        val candidateHost = try {
            extractValidatedHost(candidateUrl)
        } catch (e: BrowserPolicyException) {
            return false
        }
        return candidateHost == requestedHost ||
            (allowSubdomains && candidateHost.endsWith(".$requestedHost"))
    }

    fun sanitizeHtml(rawHtml: String, includeCss: Boolean): Pair<String, List<OmissionEntry>> {
        val doc = Jsoup.parse(rawHtml)
        val omissions = mutableListOf<OmissionEntry>()

        val activeTags = listOf("script", "noscript", "iframe", "object", "embed", "form")
        for (tagName in activeTags) {
            val found = doc.select(tagName)
            if (found.isNotEmpty()) {
                found.remove()
                omissions.add(
                    OmissionEntry(
                        feature = "html_$tagName",
                        reason = "active or embedded content stripped by sanitization policy"
                    )
                )
            }
        }

        if (!includeCss) {
            val styles = doc.select("style")
            val linkCss = doc.select("link[rel~=stylesheet]")
            if (styles.isNotEmpty() || linkCss.isNotEmpty()) {
                styles.remove()
                linkCss.remove()
                omissions.add(
                    OmissionEntry(
                        feature = "stylesheets",
                        reason = "CSS omitted by default (enable Keep Same-Origin CSS to retain)"
                    )
                )
            }
        }

        val metaRefresh = doc.select("meta[http-equiv~=refresh]")
        if (metaRefresh.isNotEmpty()) {
            metaRefresh.remove()
            omissions.add(
                OmissionEntry(
                    feature = "meta_refresh",
                    reason = "automatic client redirects are omitted"
                )
            )
        }

        val unsafeSvg = doc.select("svg script, svg foreignObject, svg animate, svg set")
        var strippedHandlers = unsafeSvg.isNotEmpty()
        unsafeSvg.remove()

        val urlAttrs = setOf("href", "src", "action", "formaction", "poster", "xlink:href")
        for (el in doc.allElements) {
            val toRemove = mutableListOf<String>()
            for (attr in el.attributes()) {
                val key = attr.key.lowercase(Locale.ROOT)
                val value = attr.value.trim()
                if (key.startsWith("on") || key == "srcdoc" || key == "integrity") {
                    toRemove.add(attr.key)
                    strippedHandlers = true
                } else if (!includeCss && key == "style") {
                    toRemove.add(attr.key)
                } else if (key in urlAttrs && scriptSchemeRegex.containsMatchIn(value)) {
                    toRemove.add(attr.key)
                    strippedHandlers = true
                }
            }
            for (k in toRemove) {
                el.removeAttr(k)
            }
        }

        if (strippedHandlers) {
            omissions.add(
                OmissionEntry(
                    feature = "event_handlers_or_script_urls",
                    reason = "live event handlers and executable URLs cannot be represented safely"
                )
            )
        }

        return Pair(doc.outerHtml(), omissions)
    }

    fun sha256Hex(content: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(content.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
