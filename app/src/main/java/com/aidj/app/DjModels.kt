package com.aidj.app

import androidx.compose.runtime.Immutable

enum class DjRepeatMode { OFF, ONE }
enum class DjOrderMode { SEQUENTIAL, SHUFFLE, SMART_SHUFFLE }
enum class SleepTimerMode { OFF, COUNTDOWN, AT_TIME, END_OF_TRACK, END_OF_PLAYLIST, END_OF_QUEUE }

@Immutable
data class SleepTimerState(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val remainingMs: Long = 0L,
    val targetClockMs: Long = 0L,
    val tracksLeft: Int = 0,
    val isFadingOut: Boolean = false
) {
    val isActive: Boolean get() = mode != SleepTimerMode.OFF
}

@Immutable
data class DjUiState(
    val tracksCount: Int = 0,
    val allTracks: List<Track> = emptyList(),
    val libraryRev: Int = 0,
    val indexedCount: Int = 0,
    val queue: List<Track> = emptyList(),
    val queueIndex: Int = 0,
    val current: Track? = null,
    val next: Track? = null,
    val isPlaying: Boolean = false,
    val isMixing: Boolean = false,
    val mixProgress: Float = 0f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val crossfadeSec: Float = 9f,
    val quickFadeMs: Int = 250,
    val playPauseFadeMs: Int = 350,
    val autoMix: Boolean = true,
    val bassSwap: Boolean = true,
    val vocalDuckMix: Boolean = true,
    val repeatMode: DjRepeatMode = DjRepeatMode.OFF,
    val smartDj: Boolean = true,
    val orderMode: DjOrderMode = DjOrderMode.SMART_SHUFFLE,
    val discoveryMode: DjDiscoveryMode = DjDiscoveryMode.BALANCED,
    val mixLengthMode: MixLengthMode = MixLengthMode.FULL,
    val mixFxProfile: MixFxProfile = MixFxProfile.SMOOTH,
    val activeMixStyleLabel: String = "",
    val activeMidOutMs: Long = 0L,
    val tempoMatch: Boolean = true,
    val lufsNorm: Boolean = true,
    val lufsTarget: Float = -11f,
    val prevRewinds: Boolean = true,
    val autoAnalyze: Boolean = true,
    val eqSessionCount: Int = 0,
    val tracksSinceLastDj: Int = 0,
    val nextDjTarget: Int = 6,
    val activeMoodLabel: String = "",
    val activeContextLabel: String = "",
    val activeContextCount: Int = 0,
    val isRequestBusy: Boolean = false,
    val activeOutputSpec: String = "",
    val status: String = "Tap Play — DJ is ready",
)
