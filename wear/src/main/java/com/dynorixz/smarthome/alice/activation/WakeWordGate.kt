package com.dynorixz.smarthome.alice.activation

/** Only a completed, confident standalone wake phrase can start a new conversation. */
internal class WakeWordGate {
    private var lastAccepted: Long? = null
    fun accept(text: String, confidences: List<Double>, nowMs: Long): Boolean {
        val words = text.trim().lowercase(java.util.Locale.ROOT).split(Regex("\\s+"))
        if (words !in listOf(listOf("алиса"), listOf("эй", "алиса"), listOf("слушай", "алиса"))) return false
        if (confidences.size != words.size || confidences.any { !it.isFinite() || it < 0.85 || it > 1.0 }) return false
        val last = lastAccepted
        if (nowMs < 0 || last != null && (nowMs < last || nowMs - last < 8_000)) return false
        lastAccepted = nowMs
        return true
    }
}
