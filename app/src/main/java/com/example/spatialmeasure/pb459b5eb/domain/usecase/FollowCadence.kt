package com.example.spatialmeasure.pb459b5eb.domain.usecase

/** Request cadence, not a claim about the physical camera's frame rate. */
internal class FollowCadence {
    private var previous = emptySet<Long>()
    private var fastUntil = Long.MIN_VALUE

    fun period(at: Long, targets: Set<Long>, visible: Set<Long>): Long {
        if (targets.isEmpty()) fastUntil = Long.MIN_VALUE
        else if (previous != targets || targets.any { it in visible }) fastUntil = at + 1500L
        previous = targets
        return if (at <= fastUntil) FAST_MS else NORMAL_MS
    }

    companion object {
        const val FAST_MS = 33L
        const val NORMAL_MS = 75L
    }
}
