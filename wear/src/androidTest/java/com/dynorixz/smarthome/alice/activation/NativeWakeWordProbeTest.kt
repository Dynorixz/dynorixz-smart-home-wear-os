package com.dynorixz.smarthome.alice.activation

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.vosk.Model
import org.vosk.Recognizer

/**
 * Real Android JNI probe, without a microphone, network, assistant role or running activation service.
 * Fixtures contain synthetic speech only (anonymous public Alice TTS, 2026-11-27):
 * positive = "Алиса", negative = "Привет, как дела", similar = "Лиса", olesya = "Олеся".
 * Each is signed PCM16 LE / mono / 16 kHz, followed by three seconds of digital silence.
 * This verifies these fixtures; it does not measure accuracy or battery use on a real watch.
 */
@RunWith(AndroidJUnit4::class)
class NativeWakeWordProbeTest {
    @Test
    fun nativeModelAcceptsAliceAndRejectsGreetingAndAcousticNeighbours() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val fixtureAssets = instrumentation.context.assets
        // Never reuse the production service's extracted model or its ready marker.
        val extraction = File(target.noBackupFilesDir, "native-hotword-probe/$MODEL_SHA256/${UUID.randomUUID()}")
        check(extraction.mkdirs()) { "Cannot create the private probe model directory" }
        val results = JSONArray()
        val report = JSONObject()
            .put("engine", "vosk-android:0.3.75")
            .put("api", Build.VERSION.SDK_INT)
            .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            .put("modelSha256", MODEL_SHA256)
            .put("grammar", JSONArray(LocalWakeWord.GRAMMAR))
            .put("endpointMode", "SHORT")
            .put("syntheticFixturesOnly", true)
            .put("cases", results)
        try {
            val modelDirectory = extractVerifiedModel(target, extraction)
            Model(modelDirectory.absolutePath).use { model ->
                for (fixture in FIXTURES) {
                    val bytes = fixtureAssets.open("hotword/${fixture.name}.pcm").use { it.readBytes() }
                    assertEquals("Fixture checksum: ${fixture.name}", fixture.sha256, sha256(bytes))
                    assertTrue("Whole PCM16 samples required", bytes.isNotEmpty() && bytes.size % 2 == 0)
                    val samples = ShortArray(bytes.size / 2)
                    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                    val endpoints = JSONArray()
                    val gate = WakeWordGate()
                    var acceptedEndpoints = 0
                    var acceptedText: String? = null
                    var tail = ""
                    Recognizer(model, SAMPLE_RATE.toFloat(), LocalWakeWord.GRAMMAR).use { recognizer ->
                        recognizer.setWords(true)
                        recognizer.setEndpointerMode(Recognizer.EndpointerMode.SHORT)
                        val chunk = ShortArray(1_600)
                        var offset = 0
                        while (offset < samples.size) {
                            val count = minOf(chunk.size, samples.size - offset)
                            samples.copyInto(chunk, startIndex = offset, endIndex = offset + count)
                            offset += count
                            if (recognizer.acceptWaveForm(chunk, count)) {
                                val result = JSONObject(recognizer.result)
                                val words = result.optJSONArray("result")
                                val confidence = if (words == null) emptyList() else List(words.length()) {
                                    words.getJSONObject(it).optDouble("conf", Double.NaN)
                                }
                                val text = result.optString("text")
                                val elapsedAudioMs = offset * 1_000L / SAMPLE_RATE
                                val accepted = gate.accept(text, confidence, elapsedAudioMs)
                                if (accepted) { acceptedEndpoints++; acceptedText = text }
                                endpoints.put(JSONObject()
                                    .put("text", text)
                                    .put("confidence", JSONArray(confidence.map { if (it.isFinite()) it else JSONObject.NULL }))
                                    .put("audioMs", elapsedAudioMs)
                                    .put("gateAccepted", accepted))
                            }
                        }
                        // Diagnostic only: production wakes on an actual acceptWaveForm endpoint.
                        // A finalResult must never substitute for that event in the positive assertion.
                        tail = JSONObject(recognizer.finalResult).optString("text")
                    }
                    results.put(JSONObject()
                        .put("fixture", fixture.name)
                        .put("pcmBytes", bytes.size)
                        .put("sha256", fixture.sha256)
                        .put("endpoints", endpoints)
                        .put("finalTextDiagnosticOnly", tail)
                        .put("acceptedEndpointCount", acceptedEndpoints))
                    writeReport(target, report)
                    if (fixture.shouldWake) {
                        assertEquals("${fixture.name}: ${report}", 1, acceptedEndpoints)
                        assertEquals("The completed endpoint must contain the real wake word", "алиса", acceptedText)
                    } else {
                        assertEquals("${fixture.name} must not wake: ${report}", 0, acceptedEndpoints)
                    }
                }
            }
            report.put("passed", true)
        } finally {
            writeReport(target, report)
            // This directory was created by this test, under targetContext.noBackupFilesDir only.
            check(extraction.canonicalPath.startsWith(target.noBackupFilesDir.canonicalPath + File.separator))
            assertTrue("Delete the probe's private extraction", extraction.deleteRecursively())
        }
    }

    private fun extractVerifiedModel(context: Context, root: File): File {
        val digest = MessageDigest.getInstance("SHA-256")
        context.assets.open(MODEL_ASSET).use { input ->
            val buffer = ByteArray(64 * 1_024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        assertEquals("Bundled model SHA-256", MODEL_SHA256, hex(digest.digest()))
        val rootPath = root.canonicalPath + File.separator
        var extractedBytes = 0L
        var entries = 0
        ZipInputStream(context.assets.open(MODEL_ASSET)).use { archive ->
            val buffer = ByteArray(64 * 1_024)
            while (true) {
                val entry = archive.nextEntry ?: break
                check(++entries <= 256) { "Unexpected model entry count" }
                val destination = File(root, entry.name)
                check(!File(entry.name).isAbsolute && destination.canonicalPath.startsWith(rootPath)) {
                    "Model entry escapes private probe directory"
                }
                if (entry.isDirectory) {
                    check(destination.mkdirs() || destination.isDirectory)
                } else {
                    check(destination.parentFile!!.mkdirs() || destination.parentFile!!.isDirectory)
                    destination.outputStream().use { output ->
                        while (true) {
                            val count = archive.read(buffer)
                            if (count < 0) break
                            extractedBytes += count
                            check(extractedBytes <= 180_000_000L) { "Unexpected model extracted size" }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                archive.closeEntry() // ZipInputStream verifies each entry CRC.
            }
        }
        val model = File(root, "vosk-model-small-ru-0.22")
        for (required in listOf("am/final.mdl", "conf/model.conf", "graph/Gr.fst", "graph/HCLr.fst")) {
            assertTrue("Required bundled model file: $required", File(model, required).isFile)
        }
        assertFalse("Do not use the production readiness marker", File(root, "model-ready.sha256").exists())
        return model
    }

    private fun writeReport(context: Context, report: JSONObject) {
        val json = report.toString(2)
        File(context.cacheDir, "native-hotword-probe-report.json").writeText(json)
        Log.i("NativeWakeWordProbe", json)
    }

    private fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    private data class Fixture(val name: String, val shouldWake: Boolean, val sha256: String)

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val MODEL_ASSET = "hotword/vosk-model-small-ru-0.22.zip"
        const val MODEL_SHA256 = "961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4"
        val FIXTURES = listOf(
            Fixture("positive", true, "711a2f2d9d896d15895822ed51052821c0de3a64a4d5ee83e83a0982b1b080b0"),
            Fixture("negative", false, "22c66e55eaddff3f784c858b99914a4c56146be9e1cc2a65a6c3f196ae75cc3c"),
            Fixture("similar", false, "0a6e90ef0d765aa3c2260cdc76a8559404fc7255e4667f806951eb6ab2b18f8b"),
            Fixture("olesya", false, "e7bf7fd44c65f05de06db0404766a1ee76b137c6dafdba0b432c24d2b966a7fc"),
        )
    }
}