package com.dynorixz.smarthome.alice

import android.content.Intent

/** Only locally resolved user requests can create an effect. Remote assistant directives cannot. */
internal sealed interface AliceEffect {
    val ticket: Long
    data class Launch(override val ticket: Long, val intent: Intent, val confirmation: String) : AliceEffect
    data class Permission(override val ticket: Long, val permission: String) : AliceEffect
    data class WebLink(override val ticket: Long, val url: String, val onPhone: Boolean) : AliceEffect
}
