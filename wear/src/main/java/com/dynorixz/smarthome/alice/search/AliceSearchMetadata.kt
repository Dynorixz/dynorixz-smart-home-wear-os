package com.dynorixz.smarthome.alice.search

import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Reads a known search suggestion as data. No returned URL or directive is launched. */
internal object AliceSearchMetadata {
    fun query(response: JsonElement): String? = query(response, 0)

    private fun query(response: JsonElement, depth: Int): String? = if (depth > 24) null else when (response) {
        is JsonObject -> {
            val name = (response["name"] as? JsonPrimitive)?.contentOrNull
            val payload = response["payload"] as? JsonObject
            val uri = (payload?.get("uri") as? JsonPrimitive)?.contentOrNull
            val direct = if (name == "open_uri" && uri != null) searchUrlQuery(uri) else null
            direct ?: response.values.firstNotNullOfOrNull { query(it, depth + 1) }
        }
        is JsonArray -> response.firstNotNullOfOrNull { query(it, depth + 1) }
        else -> null
    }

    private fun searchUrlQuery(raw: String): String? {
        if (raw.length > 4096) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotBlank() || url.password.isNotBlank() ||
            url.host !in setOf("yandex.ru", "www.yandex.ru", "yandex.com", "www.yandex.com") ||
            url.pathSegments.firstOrNull() != "search") return null
        return (url.queryParameter("text") ?: url.queryParameter("q"))?.let(SearchQueries::clean)?.takeIf { it.isNotBlank() }
    }
}
