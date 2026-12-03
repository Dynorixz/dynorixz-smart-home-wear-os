package com.dynorixz.smarthome.alice.search

import java.io.IOException
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

/** Turns source documents into text-only, bounded cards. Source text never becomes an executable instruction. */
internal object SearchParsers {
    private val json = Json { ignoreUnknownKeys = true }

    fun duckDuckGo(html: String): List<SearchResult> {
        val doc = Jsoup.parse(html, "https://lite.duckduckgo.com/")
        if (doc.select("#challenge-form, .anomaly-modal, form[action*=anomaly]").isNotEmpty()) {
            throw IOException("Search challenge required")
        }
        val links = doc.select("a.result-link")
        if (links.isEmpty() && doc.select(".no-results").isEmpty() && !doc.text().contains("No results found", true)) {
            throw IOException("Unexpected search response")
        }
        val results = links.mapNotNull { link ->
            val url = resultUrl(link.attr("href")) ?: return@mapNotNull null
            val title = text(link.text(), 180).takeIf { it.isNotBlank() } ?: return@mapNotNull null
            var row = link.closest("tr")?.nextElementSibling()
            var snippet = ""
            repeat(3) {
                val current = row ?: return@repeat
                if (current.select("a.result-link").isNotEmpty()) { row = null; return@repeat }
                val content = current.selectFirst(".result-snippet")
                if (content != null && snippet.isBlank()) snippet = text(content.text(), 360)
                row = current.nextElementSibling()
            }
            SearchResult(title, snippet, url, url.toHttpUrl().host.removePrefix("www."))
        }.distinctBy { it.url.substringBefore('#') }.take(SearchRepository.RESULT_LIMIT)
        if (links.isNotEmpty() && results.isEmpty()) throw IOException("No usable HTTPS results")
        return results
    }

    fun wikipedia(body: String): List<SearchResult> = try {
        val root = json.parseToJsonElement(body).jsonObject
        if (root["error"] != null) throw IOException("Encyclopedia unavailable")
        val results = (root["query"] as? JsonObject)?.get("search") as? JsonArray
            ?: throw IOException("Unexpected encyclopedia response")
        results.mapNotNull { item ->
            val value = item as? JsonObject ?: return@mapNotNull null
            val rawTitle = (value["title"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl) } ?: return@mapNotNull null
            val title = text(rawTitle, 180)
            val snippet = text(Jsoup.parse((value["snippet"] as? JsonPrimitive)?.contentOrNull.orEmpty()).text(), 360)
            val url = "https://ru.wikipedia.org/".toHttpUrl().newBuilder()
                .addPathSegment("wiki").addPathSegment(rawTitle.replace(' ', '_')).build().toString()
            SearchResult(title, snippet, url, "ru.wikipedia.org")
        }.distinctBy { it.url }.take(SearchRepository.RESULT_LIMIT)
    } catch (error: IOException) { throw error }
    catch (error: Exception) { throw IOException("Unreadable encyclopedia response", error) }

    /** Only HTTPS off-site links, including DDG's ordinary encoded result wrapper. */
    fun resultUrl(raw: String): String? {
        if (raw.length > 4096 || raw.any { it.isISOControl() }) return null
        val candidate = when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("/l/?") -> "https://duckduckgo.com$raw"
            else -> raw
        }
        var url = candidate.toHttpUrlOrNull() ?: return null
        if (url.host in setOf("duckduckgo.com", "www.duckduckgo.com")) {
            if (url.encodedPath != "/l/") return null
            url = url.queryParameter("uddg")?.toHttpUrlOrNull() ?: return null
        }
        if (!url.isHttps || url.username.isNotBlank() || url.password.isNotBlank()) return null
        val host = url.host
        if (!host.contains('.') || host.contains(':') || host.all { it.isDigit() || it == '.' } ||
            host.endsWith(".local") || host.endsWith(".localhost") || host.endsWith(".internal") ||
            host in setOf("duckduckgo.com", "www.duckduckgo.com")) return null
        return url.toString().takeIf { it.length <= 2048 }
    }

    private fun text(value: String, limit: Int) = value.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim().take(limit)
}
