package com.dynorixz.smarthome.alice.search

import com.dynorixz.smarthome.alice.AliceVoiceClient
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test

class AliceSearchTransportTest {
    @Test fun searchHintIsCorrelatedToCurrentReplyAndNeverExecuted() = runBlocking {
        val server = MockWebServer()
        fun message(name: String, ref: String, payload: JsonObject) = buildJsonObject {
            putJsonObject("directive") {
                putJsonObject("header") { put("name", name); put("namespace", "Vins"); put("refMessageId", ref) }
                put("payload", payload)
            }
        }.toString()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val event = Json.parseToJsonElement(text).jsonObject.getValue("event").jsonObject
                val header = event.getValue("header").jsonObject
                when (header.getValue("name").jsonPrimitive.content) {
                    "SynchronizeState" -> webSocket.send(message("SynchronizeStateResponse", "", buildJsonObject {}))
                    "TextInput" -> {
                        val payload = buildJsonObject {
                            putJsonObject("response") {
                                putJsonArray("directives") { add(buildJsonObject {
                                    put("name", "open_uri")
                                    putJsonObject("payload") { put("uri", "https://yandex.ru/search/touch/?text=Galaxy+Watch") }
                                }) }
                            }
                            putJsonObject("voice_response") { put("has_voice_response", false) }
                        }
                        webSocket.send(message("VinsResponse", "unrelated-request", payload))
                        webSocket.send(message("VinsResponse", header.getValue("messageId").jsonPrimitive.content, payload))
                    }
                }
            }
        }))
        server.start()
        try {
            val reply = AliceVoiceClient("test", server.url("/").toString().replace("http:", "ws:")).ask("Найди Galaxy Watch")
            assertEquals("Galaxy Watch", reply.searchQuery)
            assertTrue(reply.externalAction)
            assertTrue(reply.audio.isEmpty())
            assertEquals(1, server.requestCount)
        } finally { server.shutdown() }
    }
}
