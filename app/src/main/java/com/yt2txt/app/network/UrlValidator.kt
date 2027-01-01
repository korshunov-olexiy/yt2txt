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

data class BatchUrlParseResult(
    val validUrls: List<UrlValidationResult.Valid>,
    val errors: List<String>
)

object UrlValidator {

    private val URL_REGEX = Regex("""https?://(?:\[[0-9a-f:.]+\][^\s<>"'()\[\]{}]*|[^\s<>"'()\[\]{}]+)""", RegexOption.IGNORE_CASE)

    private val YOUTUBE_HOSTS = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "www.youtu.be"
    )

    private val EXTRACTOR_BASE_DOMAINS = setOf(
        "youtube.com",
        "youtu.be",
        "tiktok.com",
        "instagram.com",
        "instagr.am",
        "facebook.com",
        "fb.watch",
        "fb.com",
        "threads.net",
        "threads.com",
        "x.com",
        "twitter.com",
        "vimeo.com",
        "twitch.tv",
        "reddit.com",
        "redd.it",
        "soundcloud.com",
        "dailymotion.com",
        "dai.ly",
        "t.me",
        "streamable.com",
        "rumble.com",
        "ted.com",
        "bilibili.com",
        "b23.tv",
        "loom.com",
        "kick.com",
        "pinterest.com",
        "pin.it",
        "linkedin.com"
    )

    fun extractFirstUrl(sharedText: String): String? {
        val match = URL_REGEX.find(sharedText) ?: return null
        return match.value.trimEnd('.', ',', ';', ')', '!', '?')
    }

    fun extractAllUrls(rawText: String): List<String> {
        return URL_REGEX.findAll(rawText)
            .map { it.value.trimEnd('.', ',', ';', ')', '!', '?') }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    }

    /**
     * Parses one or many URLs entered line-by-line (or pasted as a text block).
     * Deduplicates valid normalized URLs and reports invalid lines clearly.
     */
    fun parseBatchUrls(rawText: String): BatchUrlParseResult {
        val valid = mutableListOf<UrlValidationResult.Valid>()
        val seen = LinkedHashSet<String>()
        val errors = mutableListOf<String>()

        val nonEmptyLines = rawText.lines()
            .mapIndexed { idx, line -> (idx + 1) to line.trim() }
            .filter { it.second.isNotEmpty() }

        for ((lineNum, line) in nonEmptyLines) {
            val foundInLine = extractAllUrls(line)
            val candidates = if (foundInLine.isNotEmpty()) foundInLine else listOf(line)
            for (cand in candidates) {
                when (val res = validateUrlSyntax(cand)) {
                    is UrlValidationResult.Valid -> {
                        if (seen.add(res.normalizedUrl)) {
                            valid.add(res)
                        }
                    }
                    is UrlValidationResult.Invalid -> {
                        errors.add("Рядок $lineNum: ${res.reason}")
                    }
                }
            }
        }
        return BatchUrlParseResult(validUrls = valid, errors = errors)
    }

    fun isYouTubeUrl(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return false
        return host in YOUTUBE_HOSTS
    }

    fun isKnownExtractorUrl(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return false
        return EXTRACTOR_BASE_DOMAINS.any { domain ->
            host == domain || host.endsWith(".$domain")
        }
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
                    addr.isSiteLocalAddress || addr.isMulticastAddress || isUniqueLocal(addr)
                ) {
                    return "Адреса вказує на приватну або локальну мережу й заблокована."
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun isUniqueLocal(address: InetAddress): Boolean =
        address is java.net.Inet6Address && (address.address[0].toInt() and 0xfe) == 0xfc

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
        // OkHttp has already parsed and canonicalized any numeric IPv6 literal.
        if (':' in host) {
            val ip = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return true
            return ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress ||
                ip.isSiteLocalAddress || ip.isMulticastAddress || isUniqueLocal(ip)
        }
        return false
    }
}
