package com.dynorixz.smarthome.alice.search

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal data class SearchResult(val title: String, val snippet: String, val url: String, val site: String)
internal data class SearchPage(
    val query: String,
    val results: List<SearchResult>,
    val provider: String,
    val notice: String? = null,
)

internal class SearchUnavailableException(cause: Throwable? = null) : IOException(
    "Поиск сейчас недоступен. Проверьте интернет и попробуйте позже.", cause,
)

/** Independent public search transport: no Home interceptor, account token, contact lookup or cookies. */
internal class SearchRepository(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(11, TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false).build(),
    private val endpoint: HttpUrl = "https://lite.duckduckgo.com/lite/".toHttpUrl(),
    private val encyclopediaEndpoint: HttpUrl = "https://ru.wikipedia.org/w/api.php".toHttpUrl(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Cached(val savedAt: Long, val page: SearchPage)
    private val cache = object : LinkedHashMap<String, Cached>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 8
    }
    private var primaryBackoffUntil = 0L

    suspend fun search(rawQuery: String): SearchPage = withTimeout(23_000) {
        val query = SearchQueries.clean(rawQuery)
        require(query.isNotBlank()) { "Что найти в интернете?" }
        val key = SearchQueries.cacheKey(query)
        synchronized(cache) { cache[key]?.takeIf { now() - it.savedAt in 0..CACHE_MS }?.page }
            ?.let { return@withTimeout it.copy(query = query) }
        val primaryAllowed = synchronized(cache) { now() >= primaryBackoffUntil }
        if (primaryAllowed) {
            try {
                val url = endpoint.newBuilder().addQueryParameter("q", query).addQueryParameter("kl", "ru-ru").build()
                val html = fetch(url, "text/html")
                val results = withContext(Dispatchers.Default) { SearchParsers.duckDuckGo(html) }
                val page = SearchPage(query, results, "DuckDuckGo",
                    if (results.isEmpty()) "Совпадений нет. Попробуйте уточнить запрос." else null)
                remember(key, page)
                return@withTimeout page
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (unavailable: IOException) {
                // A challenge is not retried or bypassed. Avoid repeatedly hitting a blocked provider.
                synchronized(cache) { primaryBackoffUntil = now() + BACKOFF_MS }
            }
        }
        try {
            val url = encyclopediaEndpoint.newBuilder()
                .addQueryParameter("action", "query").addQueryParameter("list", "search")
                .addQueryParameter("srsearch", query).addQueryParameter("srlimit", RESULT_LIMIT.toString())
                .addQueryParameter("format", "json").addQueryParameter("utf8", "1").build()
            val document = fetch(url, "application/json")
            val results = withContext(Dispatchers.Default) { SearchParsers.wikipedia(document) }
            val page = SearchPage(query, results, "Википедия", if (results.isEmpty())
                "Веб-поиск временно недоступен. В Википедии совпадений тоже нет. Попробуйте позже."
                else "Веб-поиск временно недоступен. Показаны статьи Википедии.")
            remember(key, page)
            page
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (unavailable: IOException) { throw SearchUnavailableException(unavailable) }
    }

    private fun remember(key: String, page: SearchPage) {
        if (page.results.isNotEmpty()) synchronized(cache) { cache[key] = Cached(now(), page) }
    }

    private suspend fun fetch(url: HttpUrl, accept: String): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url).header("Accept", accept)
            .header("User-Agent", "DynorixzHome/1.10.0 (Wear OS; https://github.com/Dynorixz/dynorixz-smart-home-wear-os)")
            .build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!continuation.isActive) return
                    try {
                        // 202 is the provider's challenge page, not a set of search results.
                        if (response.code != 200) throw IOException("Search provider unavailable (${response.code})")
                        val body = response.body
                        if (body.contentLength() > MAX_PAGE_BYTES) throw IOException("Oversized search response")
                        val bytes = ByteArrayOutputStream()
                        body.byteStream().use { input ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count == -1) break
                                if (bytes.size() + count > MAX_PAGE_BYTES) throw IOException("Oversized search response")
                                bytes.write(buffer, 0, count)
                            }
                        }
                        val text = String(bytes.toByteArray(), body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
                        if (continuation.isActive) continuation.resume(text)
                    } catch (error: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(IOException("Unreadable search response", error))
                    }
                }
            }
        })
    }

    companion object {
        internal const val RESULT_LIMIT = 5
        private const val MAX_PAGE_BYTES = 512_000
        private const val CACHE_MS = 120_000L
        private const val BACKOFF_MS = 120_000L
    }
}
