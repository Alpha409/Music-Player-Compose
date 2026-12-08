package com.example.musicplayercompose.smart.core

import java.net.URI

/**
 * Every external URL (shared links, provider download links, redirects) goes through here before the app
 * fetches it. Only HTTPS to a named host is allowed, and download hosts must belong to the provider that
 * produced the link, so a tampered API response can't point the downloader somewhere else.
 */
object UrlValidator {

    private val privateHostPatterns = listOf(
        Regex("^localhost$"),
        Regex("^127\\..*"),
        Regex("^10\\..*"),
        Regex("^192\\.168\\..*"),
        Regex("^172\\.(1[6-9]|2\\d|3[01])\\..*"),
        Regex("^169\\.254\\..*"),
        Regex("^0\\..*"),
        Regex("^\\[?::1]?$"),
        Regex("^\\[?f[cd][0-9a-f]{2}:.*", RegexOption.IGNORE_CASE)
    )

    fun parseHttps(url: String?): URI? {
        if (url.isNullOrBlank() || url.length > 4096) return null
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.host?.lowercase() ?: return null
        if (host.isEmpty() || privateHostPatterns.any { it.matches(host) }) return null
        if (uri.userInfo != null) return null
        return uri
    }

    fun isSafeHttps(url: String?): Boolean = parseHttps(url) != null

    /** True when [url] is safe HTTPS and its host equals or is a subdomain of one of [allowedHostSuffixes]. */
    fun isAllowedHost(url: String?, allowedHostSuffixes: Collection<String>): Boolean {
        val host = parseHttps(url)?.host?.lowercase() ?: return false
        return allowedHostSuffixes.any { suffix ->
            val s = suffix.lowercase().trimStart('.')
            host == s || host.endsWith(".$s")
        }
    }
}
