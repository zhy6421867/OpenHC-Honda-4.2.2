package io.github.gcbond.openhc.settings

import io.github.gcbond.openhc.connection.Phase

enum class PendingSetting {
    FPS, UI_SCALE, CLARITY, FULL_SCREEN, MEDIA_KEYS, AUDIO_ENABLED, AUDIO_DELAY, NAVIGATION_STREAM, MEDIA_STREAM,
}

object ReconnectReminder {
    fun wiredUsesOldSettings(phase: Phase): Boolean = when (phase) {
        Phase.IDLE, Phase.STOPPING, Phase.REPLUG_REQUIRED -> false
        else -> true
    }

    fun changed(
        before: Map<PendingSetting, String>,
        after: Map<PendingSetting, String>,
        wiredActive: Boolean,
    ): List<PendingSetting> =
        if (wiredActive) PendingSetting.values().filter { before[it] != after[it] } else emptyList()
}
