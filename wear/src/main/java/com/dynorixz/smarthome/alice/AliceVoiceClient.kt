package com.dynorixz.smarthome.alice

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import com.dynorixz.smarthome.alice.search.AliceSearchMetadata

internal data class AliceReply(val recognized: String = "", val text: String = "", val audio: ByteArray = byteArrayOf(), val externalAction: Boolean = false, val searchQuery: String? = null)

/** Native JSON/binary voice transport. This client never receives the Home OAuth token. */
internal class AliceVoiceClient(
    private val deviceId: String,
    private val endpoint: String = "wss://uniproxy.alice.yandex.net/uni.ws",
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(35, TimeUnit.SECONDS).build(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun recognize(audio: ByteArray): AliceReply {
        require(audio.size in 1..MAX_AUDIO_BYTES)
        return exchange(audio = audio)
    }

    suspend fun ask(text: String): AliceReply = exchange(text = text.take(2000))
    suspend fun speak(text: String): AliceReply = exchange(text = text.take(2000), synthesis = true)

    private suspend fun exchange(audio: ByteArray? = null, text: String = "", synthesis: Boolean = false): AliceReply =
        withTimeout(35_000) {
            suspendCancellableCoroutine { continuation ->
                val requestId = id()
                val utterance = text
                var socket: WebSocket? = null
                var sequence = 1
                var sent = false
                var voiceStream = -1
                var recognized = ""
                var answer = if (synthesis) text else ""
                var externalAction = false
                var searchQuery: String? = null
                val output = ByteArrayOutputStream()
                fun fail(error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                    socket?.cancel()
                }
                fun finish() {
                    if (continuation.isActive) continuation.resume(AliceReply(recognized, answer, output.toByteArray(), externalAction, searchQuery))
                    socket?.close(1000, "Complete")
                }
                fun send(namespace: String, name: String, payload: JsonObject, messageId: String = id(), ref: String? = null, stream: Int? = null) {
                    socket?.send(buildJsonObject {
                        putJsonObject("event") {
                            putJsonObject("header") {
                                put("namespace", namespace); put("name", name); put("seqNumber", sequence++)
                                put("messageId", messageId)
                                ref?.let { put("refMessageId", it) }; stream?.let { put("streamId", it) }
                            }
                            put("payload", payload)
                        }
                    }.toString())
                }
                val listener = object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        socket = webSocket
                        if (!continuation.isActive) { webSocket.cancel(); return }
                        send("System", "SynchronizeState", buildJsonObject {
                            // Anonymous public voice client identifier, not a user's access token.
                            put("auth_token", PUBLIC_CLIENT); put("uuid", deviceId)
                            putJsonObject("vins") { putJsonObject("application") {
                                put("app_id", APP_ID); put("platform", "android"); put("device_id", deviceId)
                            } }
                            put("supported_features", JsonArray(emptyList()))
                            putJsonObject("request") { put("experiments", JsonArray(emptyList())) }
                            put("speechkitVersion", "4.16.7")
                        })
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (!continuation.isActive) return
                        try {
                            require(text.length <= 512_000) { "Oversized voice response" }
                            val root = json.parseToJsonElement(text).jsonObject
                            val directive = root.obj("directive")
                            val header = directive.obj("header")
                            val payload = directive.obj("payload")
                            when (header.string("name")) {
                                "Ping" -> send("System", "Pong", buildJsonObject {}, ref = header.string("messageId"))
                                "SynchronizeStateResponse" -> if (!sent) {
                                    sent = true
                                    if (synthesis) send("TTS", "Generate", buildJsonObject {
                                        put("text", utterance); put("lang", "ru-RU")
                                    }, messageId = requestId)
                                    else {
                                        val body = request(utterance, audio != null).toMutableMap()
                                        body["header"] = buildJsonObject { put("request_id", requestId); put("dialog_id", "") }
                                        send("Vins", if (audio != null) "VoiceInput" else "TextInput", JsonObject(body),
                                            messageId = requestId, stream = if (audio != null) 1 else null)
                                        audio?.let { input ->
                                            var offset = 0
                                            while (offset < input.size) {
                                                val length = minOf(4096, input.size - offset)
                                                val packet = ByteBuffer.allocate(length + 4).putInt(1).put(input, offset, length).array()
                                                webSocket.send(packet.toByteString())
                                                offset += length
                                            }
                                            webSocket.send(buildJsonObject { putJsonObject("streamcontrol") {
                                                put("action", 0); put("reason", 0); put("streamId", 1); put("messageId", requestId)
                                            } }.toString())
                                        }
                                    }
                                }
                                "InvalidAuth", "EventException" -> fail(IOException("Сервис Алисы отклонил запрос"))
                            }
                            if (header.string("namespace") == "ASR" && header.string("refMessageId") == requestId &&
                                payload["endOfUtt"]?.jsonPrimitive?.booleanOrNull == true && payload["doNotSendToClient"]?.jsonPrimitive?.booleanOrNull != true) {
                                val first = (payload["recognition"] as? JsonArray)?.firstOrNull() as? JsonObject
                                recognized = first?.string("normalized").orEmpty().ifBlank {
                                    (first?.get("words") as? JsonArray)?.joinToString(" ") { (it as? JsonObject)?.string("value").orEmpty() }.orEmpty()
                                }
                            }
                            if (header.string("name") == "VinsResponse" && header.string("refMessageId") == requestId) {
                                externalAction = payload.obj("response").hasExternalAction()
                                searchQuery = AliceSearchMetadata.query(payload.obj("response"))
                                val voice = payload.obj("voice_response")
                                answer = voice.obj("output_speech").string("text").ifBlank {
                                    payload.obj("response").obj("card").string("text")
                                }
                                if (voice["has_voice_response"]?.jsonPrimitive?.booleanOrNull == false) finish()
                            }
                            if (header.string("namespace") == "TTS" && header.string("name") == "Speak" && header.string("refMessageId") == requestId) {
                                voiceStream = header["streamId"]?.jsonPrimitive?.intOrNull ?: -1
                            }
                            val control = root.obj("streamcontrol")
                            if (voiceStream >= 0 && control["streamId"]?.jsonPrimitive?.intOrNull == voiceStream &&
                                control["action"]?.jsonPrimitive?.intOrNull == 0) {
                                if (control["reason"]?.jsonPrimitive?.intOrNull != 0) fail(IOException("Озвучка прервалась")) else finish()
                            }
                        } catch (error: Exception) { fail(IOException("Некорректный ответ голосового сервиса", error)) }
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        if (bytes.size < 4 || !continuation.isActive) return
                        val data = bytes.toByteArray()
                        if (ByteBuffer.wrap(data, 0, 4).int == voiceStream) {
                            if (output.size() + data.size - 4 > MAX_AUDIO_BYTES) { fail(IOException("Слишком длинный ответ")); return }
                            output.write(data, 4, data.size - 4)
                        }
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail(IOException("Не удалось связаться с Алисой", t))
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (continuation.isActive) fail(IOException("Соединение с Алисой закрыто"))
                    }
                }
                socket = client.newWebSocket(Request.Builder().url(endpoint)
                    .header("Origin", "https://alice.yandex.ru")
                    .header("User-Agent", "DynorixzSmartHome/1.10.1 (Wear OS; native)").build(), listener)
                continuation.invokeOnCancellation { socket.cancel() }
            }
        }

    private fun request(text: String, voice: Boolean): JsonObject = buildJsonObject {
        putJsonObject("application") {
            put("app_id", APP_ID); put("app_version", "1.10.1"); put("platform", "android")
            put("os_version", "Wear OS"); put("uuid", deviceId); put("device_id", deviceId)
            put("lang", "ru-RU"); put("timezone", java.util.TimeZone.getDefault().id)
            put("timestamp", (System.currentTimeMillis() / 1000).toString())
        }
        putJsonObject("request") {
            putJsonObject("event") { put("type", if (voice) "voice_input" else "text_input"); if (!voice) put("text", text) }
            put("voice_session", true); put("experiments", JsonArray(emptyList()))
            putJsonObject("additional_options") {
                put("origin_domain", "alice.yandex.ru"); put("supported_features", JsonArray(emptyList()))
                put("unsupported_features", JsonArray(emptyList()))
            }
            putJsonObject("environment_state") { putJsonArray("endpoints") {
                add(buildJsonObject { put("id", deviceId); put("capabilities", JsonArray(emptyList())) })
            } }
        }
        put("format", "audio/ogg;codecs=opus"); put("topic", "desktopgeneral")
        if (voice) { put("mime", "audio/ogg;codecs=opus"); put("punctuation", true) }
    }

    companion object {
        private const val APP_ID = "ru.yandex.webstandalone.desktop"
        private const val PUBLIC_CLIENT = "effd5a3f-fd42-4a18-83a1-61766a6d0924"
        private const val MAX_AUDIO_BYTES = 2 * 1024 * 1024
        private fun id() = UUID.randomUUID().toString().replace("-", "")
    }
}

private fun JsonObject.obj(key: String): JsonObject = this[key] as? JsonObject ?: JsonObject(emptyMap())
private fun JsonObject.string(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonElement.hasExternalAction(): Boolean = when (this) {
    is JsonObject -> string("name") in setOf("open_uri", "open_link", "open_app") || values.any { it.hasExternalAction() }
    is JsonArray -> any { it.hasExternalAction() }
    else -> false
}
