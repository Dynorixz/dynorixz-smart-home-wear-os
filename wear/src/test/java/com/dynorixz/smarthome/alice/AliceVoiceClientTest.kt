package com.dynorixz.smarthome.alice

import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Test

class AliceVoiceClientTest {
    private val json = Json
    private fun message(name: String, namespace: String, payload: JsonObject, ref: String = "", stream: Int? = null) = buildJsonObject {
        putJsonObject("directive") {
            putJsonObject("header") { put("name", name); put("namespace", namespace); put("refMessageId", ref); stream?.let { put("streamId", it) } }
            put("payload", payload)
        }
    }.toString()

    @Test fun synthesisUsesOnlyTheRequestedAudioStreamAndNoHomeCredentials() = runBlocking {
        val server = MockWebServer()
        val expected = "OggS-test-audio".toByteArray()
        var requestText = ""
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val event = json.parseToJsonElement(text).jsonObject.getValue("event").jsonObject
                val header = event.getValue("header").jsonObject
                when (header.getValue("name").jsonPrimitive.content) {
                    "SynchronizeState" -> webSocket.send(message("SynchronizeStateResponse", "System", buildJsonObject {}))
                    "Generate" -> {
                        requestText = event.getValue("payload").jsonObject.getValue("text").jsonPrimitive.content
                        val id = header.getValue("messageId").jsonPrimitive.content
                        webSocket.send(message("Speak", "TTS", buildJsonObject { put("format", "audio/opus") }, id, 4))
                        webSocket.send(ByteBuffer.allocate(7).putInt(12).put(byteArrayOf(1,2,3)).array().toByteString())
                        webSocket.send(ByteBuffer.allocate(expected.size + 4).putInt(4).put(expected).array().toByteString())
                        webSocket.send("""{"streamcontrol":{"streamId":4,"action":0,"reason":0}}""")
                    }
                }
            }
        }))
        server.start()
        try {
            val reply = AliceVoiceClient("test-device", server.url("/").toString().replace("http:", "ws:")).speak("Проверка голоса")
            assertContentEquals(expected, reply.audio)
            assertEquals("Проверка голоса", requestText)
            assertNull(server.takeRequest(1, TimeUnit.SECONDS)?.getHeader("Authorization"))
        } finally { server.shutdown() }
    }

    @Test fun voiceUsesBinaryInputAndOnlyFinalRecognition() = runBlocking {
        val server = MockWebServer()
        val input = "OggS-microphone-fixture".toByteArray()
        val received = mutableListOf<Byte>()
        var id = ""
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val buffer = ByteBuffer.wrap(bytes.toByteArray())
                assertEquals(1, buffer.int)
                while (buffer.hasRemaining()) received += buffer.get()
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val root = json.parseToJsonElement(text).jsonObject
                val event = root["event"] as? JsonObject
                val header = event?.get("header") as? JsonObject
                when (header?.get("name")?.jsonPrimitive?.content) {
                    "SynchronizeState" -> webSocket.send(message("SynchronizeStateResponse", "System", buildJsonObject {}))
                    "VoiceInput" -> { id = header.getValue("messageId").jsonPrimitive.content }
                }
                if (root["streamcontrol"] != null) {
                    fun recognition(value: String, final: Boolean) = buildJsonObject {
                        put("endOfUtt", final)
                        putJsonArray("recognition") { add(buildJsonObject { put("normalized", value) }) }
                    }
                    webSocket.send(message("Result", "ASR", recognition("выключи", false), id))
                    webSocket.send(message("Result", "ASR", recognition("Включи люстру", true), id))
                    webSocket.send(message("VinsResponse", "Vins", buildJsonObject {
                        putJsonObject("voice_response") { put("has_voice_response", false); putJsonObject("output_speech") { put("text", "Ответ") } }
                    }, id))
                }
            }
        }))
        server.start()
        try {
            val reply = AliceVoiceClient("test-device", server.url("/").toString().replace("http:", "ws:")).recognize(input)
            assertEquals("Включи люстру", reply.recognized)
            assertContentEquals(input, received.toByteArray())
        } finally { server.shutdown() }
    }
}
