package com.nonheadless.browser

/**
 * Model classes for the provenance capture report.
 *
 * Written by Muse on 2026-11-17 — this file was NOT part of the original
 * upload. Its shape is derived exactly from how MainActivity and
 * PolicyAndSanitizer use the three classes: every field, its type, and
 * its nullability matches a constructor call or a property read in those
 * files. The one judgement call is the JSON shape of [CaptureReport.toJsonString]:
 * no JSON library is declared in the app's dependencies, so it is built
 * by hand (stdlib only) with proper string escaping. If the original
 * project had its own Models file, prefer that instead.
 */

data class ResourceEntry(
    val url: String,
    val method: String,
    val allowed: Boolean,
    val reason: String?
)

data class OmissionEntry(
    val feature: String,
    val reason: String
)

data class CaptureReport(
    val mode: String,
    val completeness: String,
    val requestedUrl: String,
    val finalUrl: String,
    val hostname: String,
    val headless: Boolean,
    val engineVersion: String,
    val capturedAtUtc: String,
    val originVerified: Boolean,
    val javascriptExecuted: Boolean,
    val rawHtmlSha256: String,
    val renderedDomSha256: String?,
    val sanitizedHtmlSha256: String,
    val sanitizedHtml: String,
    val resources: List<ResourceEntry>,
    val omissions: List<OmissionEntry>,
    val warnings: List<String>
) {
    /** Hand-built JSON (stdlib only). Mirrors the field names above. */
    fun toJsonString(): String {
        fun esc(value: String): String = buildString {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
                }
            }
            append('"')
        }
        fun strOrNull(value: String?): String = value?.let { esc(it) } ?: "null"

        val resourcesJson = resources.joinToString(",") { entry ->
            """{"url":${esc(entry.url)},"method":${esc(entry.method)},"allowed":${entry.allowed},"reason":${strOrNull(entry.reason)}}"""
        }
        val omissionsJson = omissions.joinToString(",") { entry ->
            """{"feature":${esc(entry.feature)},"reason":${esc(entry.reason)}}"""
        }
        val warningsJson = warnings.joinToString(",") { esc(it) }

        return buildString {
            append('{')
            append("\"mode\":${esc(mode)},")
            append("\"completeness\":${esc(completeness)},")
            append("\"requested_url\":${esc(requestedUrl)},")
            append("\"final_url\":${esc(finalUrl)},")
            append("\"hostname\":${esc(hostname)},")
            append("\"headless\":$headless,")
            append("\"engine_version\":${esc(engineVersion)},")
            append("\"captured_at_utc\":${esc(capturedAtUtc)},")
            append("\"origin_verified\":$originVerified,")
            append("\"javascript_executed\":$javascriptExecuted,")
            append("\"raw_html_sha256\":${esc(rawHtmlSha256)},")
            append("\"rendered_dom_sha256\":${strOrNull(renderedDomSha256)},")
            append("\"sanitized_html_sha256\":${esc(sanitizedHtmlSha256)},")
            append("\"sanitized_html\":${esc(sanitizedHtml)},")
            append("\"resources\":[$resourcesJson],")
            append("\"omissions\":[$omissionsJson],")
            append("\"warnings\":[$warningsJson]")
            append('}')
        }
    }
}
