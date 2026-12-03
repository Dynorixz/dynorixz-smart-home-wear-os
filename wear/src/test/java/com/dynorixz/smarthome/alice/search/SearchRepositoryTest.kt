package com.dynorixz.smarthome.alice.search

import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test

class SearchRepositoryTest {
    private val html = """
        <!doctype html><html><body><table>
        <tr><td>1.</td><td><a class='result-link' href='//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fwatches%3Fa%3D1%26b%3D2&amp;rut=tracking'>Часы &amp; приложения</a></td></tr>
        <tr><td></td><td class='result-snippet'>Крупный <b>экран</b> и управление.</td></tr>
        <tr><td></td><td><span class='link-text'>example.org/watches</span></td></tr>
        <tr><td>2.</td><td><a class='result-link' href='https://docs.example.org/wear'>Документация</a></td></tr>
        <tr><td></td><td class='result-snippet'>Настройка устройства.</td></tr>
        </table></body></html>
    """.trimIndent()
    private val wiki = """{"query":{"search":[{"title":"Умные часы","snippet":"Носимое <span class=\"searchmatch\">устройство</span>."}]}}"""

    @Test fun nativeWebCardsContainCleanTitlesSnippetsAndDecodedHttpsTargets() {
        val results = SearchParsers.duckDuckGo(html)
        assertEquals(2, results.size)
        assertEquals("Часы & приложения", results[0].title)
        assertEquals("Крупный экран и управление.", results[0].snippet)
        assertEquals("https://example.org/watches?a=1&b=2", results[0].url)
        assertEquals("example.org", results[0].site)
        assertEquals("Настройка устройства.", results[1].snippet)
    }

    @Test fun missingSnippetIsNotTakenFromTheNextResult() {
        val value = html.replace("<td class='result-snippet'>Крупный <b>экран</b> и управление.</td>", "<td></td>")
        assertEquals("", SearchParsers.duckDuckGo(value).first().snippet)
    }

    @Test fun unsafeSchemesCredentialsAndLocalEndpointsAreDiscarded() {
        listOf("javascript:alert(1)", "http://example.org", "https://user:password@example.org", "https://localhost/test",
            "https://192.168.31.248/", "https://host.local/", "//duckduckgo.com/y.js?ad=1").forEach {
            assertNull(SearchParsers.resultUrl(it), it)
        }
        assertEquals("https://docs.example.org/page", SearchParsers.resultUrl("https://docs.example.org/page"))
        assertEquals("https://example.org/page", SearchParsers.resultUrl("/l/?uddg=https%3A%2F%2Fexample.org%2Fpage"))
    }

    @Test fun aChallengePageNeverMasqueradesAsNoResults() {
        assertFailsWith<java.io.IOException> { SearchParsers.duckDuckGo("<form id='challenge-form'>Verify you are human</form>") }
        assertFailsWith<java.io.IOException> { SearchParsers.duckDuckGo("<html>Something unexpected</html>") }
        assertTrue(SearchParsers.duckDuckGo("<div class='no-results'>No results found</div>").isEmpty())
    }

    @Test fun successfulSearchUsesEncodedQueryNoHomeCredentialsAndShortCache() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(html))
        server.start()
        try {
            val repository = SearchRepository(endpoint = server.url("/lite/"), encyclopediaEndpoint = server.url("/wiki"))
            val page = repository.search("  умные  часы & свет ")
            assertEquals("умные часы & свет", page.query)
            assertEquals("DuckDuckGo", page.provider)
            assertNull(page.notice)
            val request = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("умные часы & свет", request.requestUrl!!.queryParameter("q"))
            assertNull(request.getHeader("Authorization"))
            assertNull(request.getHeader("Cookie"))
            assertEquals(page.results, repository.search("УМНЫЕ ЧАСЫ & СВЕТ").results)
            assertEquals(1, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun challengeFallsBackToLabelledEncyclopediaAndDoesNotKeepRetryingChallenge() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(202).setBody("challenge"))
        server.enqueue(MockResponse().setBody(wiki))
        server.enqueue(MockResponse().setBody(wiki))
        server.start()
        try {
            val repository = SearchRepository(endpoint = server.url("/lite/"), encyclopediaEndpoint = server.url("/wiki"))
            val page = repository.search("умные часы")
            assertEquals("Википедия", page.provider)
            assertContains(page.notice!!, "Веб-поиск временно недоступен")
            assertEquals("Носимое устройство.", page.results.single().snippet)
            assertTrue(page.results.single().url.startsWith("https://ru.wikipedia.org/wiki/"))
            repository.search("другой запрос")
            val paths = List(3) { server.takeRequest(1, TimeUnit.SECONDS)!!.requestUrl!!.encodedPath }
            assertEquals(listOf("/lite/", "/wiki", "/wiki"), paths)
        } finally { server.shutdown() }
    }

    @Test fun oversizedPageAndFailedFallbackProduceAnActualErrorNotInventedResults() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("x".repeat(512_001)))
        server.enqueue(MockResponse().setResponseCode(503))
        server.start()
        try {
            val repository = SearchRepository(endpoint = server.url("/lite/"), encyclopediaEndpoint = server.url("/wiki"))
            assertFailsWith<SearchUnavailableException> { repository.search("часы") }
            assertEquals(2, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun duplicateAndExcessiveResultsAreBounded() {
        val repeated = (1..12).joinToString("") { i ->
            "<tr><td><a class='result-link' href='https://example.org/${i % 8}'>Результат $i</a></td></tr>"
        }
        val results = SearchParsers.duckDuckGo("<table>$repeated</table>")
        assertEquals(5, results.size)
        assertEquals(5, results.map { it.url }.distinct().size)
    }
}
