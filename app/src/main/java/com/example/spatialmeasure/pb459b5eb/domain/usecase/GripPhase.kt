package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.PinchSample

/** Grabbing existing objects is independent of the stricter rules for creating points. */
internal enum class GripPhase { OPEN, BETWEEN, CLOSED }

internal fun PinchSample.gripPhase(): GripPhase {
    val gap = fingerGapM?.takeIf { it in 0f.. .24f }
    val strength = value?.takeIf { it in 0f..1f }
    // A completely open hand beats a stale system pinch score.
    val released = when {
        gap != null && gap >= WIDE_OPEN_M -> true
        strength != null && strength >= .65f -> false
        gap == null -> strength != null && strength < .4f
        else -> gap >= .038f || gap >= .029f && strength != null && strength < .38f
    }
    return when {
        released -> GripPhase.OPEN
        strength != null && strength >= .70f || gap != null && gap <= .025f -> GripPhase.CLOSED
        else -> GripPhase.BETWEEN
    }
}

internal const val WIDE_OPEN_M = .046f

/** Normalize once before the panel, endpoints and shutter compete for a gesture.
 * A growing joint gap is evidence of release, missing joints are not. */
internal class HandReleaseFilter {
    private var epoch = -1L
    private var last = -1000L
    private var smallest: Float? = null
    private var openingAt: Long? = null
    private var waitForClose = false

    fun accept(s: PinchSample): PinchSample? {
        if (epoch != s.epoch || s.atMs - last !in 0..165) {
            epoch = s.epoch
            waitForClose = false
            smallest = null
            openingAt = null
        }
        last = s.atMs
        val gap = s.fingerGapM?.takeIf { it in .001f.. .24f }
        val phase = s.gripPhase()
        if (phase == GripPhase.OPEN) {
            smallest = null
            openingAt = null
            waitForClose = gap != null && (s.value ?: 0f) >= .5f
            return if (waitForClose) s.copy(value = 0f) else s
        }
        if (waitForClose) {
            if (gap != null && gap <= .025f || s.value != null && s.value < .5f) waitForClose = false
            else return null // Don't let a delayed SDK score immediately grab again.
        }
        val minimum = smallest
        if (gap != null && minimum != null && gap >= .033f && gap - minimum >= .012f) {
            val started = openingAt ?: s.atMs.also { openingAt = it }
            // Do not move the grip with the separating fingers while confirming.
            if (s.atMs - started < 16) return null
            smallest = null
            openingAt = null
            waitForClose = true
            return s.copy(value = 0f)
        }
        openingAt = null
        if (phase == GripPhase.CLOSED && gap != null) smallest = minOf(minimum ?: gap,gap)
        return s
    }
}
