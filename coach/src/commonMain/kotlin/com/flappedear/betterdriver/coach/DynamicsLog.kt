package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.steering.DynamicsEvent
import com.flappedear.betterdriver.timing.steering.PossibleCause
import com.flappedear.betterdriver.timing.steering.Support
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The outer recorder time is when the window closed. The observation carries its actual onset. */
@Serializable
data class DynamicsLog(val lap: Int, val corner: Int, val observation: DynamicsEvent) {
    fun text(): String = Json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): DynamicsLog? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
    }
}

/** A weak passage may be logged for review but cannot establish a cause or suggest a message. */
internal fun CornerPass.dynamicsLog(): List<DynamicsLog> {
    val events = steering?.observations?.takeIf { it.isNotEmpty() } ?: return emptyList()
    val weak = passDoubts(this).isNotEmpty()
    return events.map { e ->
        val event = if (weak) e.copy(support = Support.Low, cause = PossibleCause.Unknown, proposal = null) else e
        DynamicsLog(lap, corner, event)
    }
}
