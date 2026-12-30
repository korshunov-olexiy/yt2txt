package com.yt2txt.app.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

sealed class UrlValidationResult {
    data class Valid(
        val normalizedUrl: String,
        val isYouTube: Boolean
    ) : UrlValidationResult()

    data class Invalid(val reason: String) : UrlValidationResult()
}

object UrlValidator {

    private val URL_REGEX = Regex("""https?://[^\s<>"'()\[\]{}]+""", RegexOption.IGNORE_CASE)

    private val YOUTUBE_HOSTS = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "www.youtu.be"
    )

    fun extractFirstUrl(sharedText: String): String? {
        val match = URL_REGEX.find(sharedText) ?: return null
        return match.value.trimEnd('.', ',', ';', ')', ']', '!', '?')
    }

    fun isYouTubeUrl(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return false
        return host in YOUTUBE_HOSTS
    }

    fun validateUrlSyntax(rawUrl: String): UrlValidationResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return UrlValidationResult.Invalid("Введіть посилання.")
        }
        val parsed = trimmed.toHttpUrlOrNull()
        if (parsed == null) {
            return UrlValidationResult.Invalid("Некоректний формат посилання. Підтримуються лише HTTPS-адреси.")
        }
        if (!parsed.scheme.equals("https", ignoreCase = true)) {
            return UrlValidationResult.Invalid("Небезпечна схема «${parsed.scheme}». Дозволено лише HTTPS-посилання.")
        }
        val host = parsed.host.lowercase()
        if (host.isBlank() || host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) {
            return UrlValidationResult.Invalid("Локальні та внутрішні адреси заборонені.")
        }
        if (isPrivateOrLoopbackLiteral(host)) {
            return UrlValidationResult.Invalid("Приватні IP-адреси заборонені.")
        }
        return UrlValidationResult.Valid(
            normalizedUrl = parsed.toString(),
            isYouTube = host in YOUTUBE_HOSTS
        )
    }

    fun validateResolvedHost(host: String): String? {
        val lower = host.lowercase()
        if (lower == "localhost" || lower.endsWith(".local") || lower.endsWith(".internal")) {
            return "Перенаправлення на локальну адресу заборонено."
        }
        return try {
            val addresses = InetAddress.getAllByName(host)
            for (addr in addresses) {
                if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress || addr.isMulticastAddress
                ) {
                    return "Адреса вказує на приватну або локальну мережу й заблокована."
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun isPrivateOrLoopbackLiteral(host: String): Boolean {
        val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(host)
        if (ipv4 != null) {
            val octets = ipv4.groupValues.drop(1).mapNotNull { it.toIntOrNull() }
            if (octets.size == 4) {
                val (a, b, _, _) = octets
                if (a == 10 || a == 127 || a == 0) return true
                if (a == 169 && b == 254) return true
                if (a == 172 && b in 16..31) return true
                if (a == 192 && b == 168) return true
            }
        }
        if (host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80")) {
            return true
        }
        return false
    }
}
