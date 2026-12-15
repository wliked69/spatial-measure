package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*

/** One explicit request, bounded in time and tied to one unchanged line and tracking epoch. */
internal class BindingSearch(val line: Span, private val began: Long) {
    private var previous: BodyMatch? = null
    private var last = -1L
    var frames = 0
        private set
    var seenObjects = false
        private set
    var hits = 0
        private set
    val candidateId get() = previous?.body?.id
    fun expired(now: Long) = now - began !in 0L..6000L
    fun accepts(frame: BodyFrame) = frame.at > last && frame.at - began in 180L..6000L

    fun confirm(frame: BodyFrame, candidate: BodyMatch?): Boolean {
        if (!accepts(frame)) return false
        frames++
        if (frame.bodies.isNotEmpty()) seenObjects = true
        if (candidate != null) hits++
        val before = previous
        val dt = frame.at - last
        last = frame.at
        previous = candidate
        if (before == null || candidate == null || dt !in 1..320) return false
        val a = before.body
        val b = candidate.body
        // A segmentation ID alone proves neither identity nor surface contact.
        val changed = a.id != b.id
        return b.center.distanceTo(a.center) < (if (changed) .016f else .034f) &&
            kotlin.math.abs(b.z.dot(a.z)) > .86f &&
            kotlin.math.abs(b.width - a.width) < .27f * a.width &&
            kotlin.math.abs(b.height - a.height) < .27f * a.height &&
            candidate.correction.distanceTo(before.correction) < .023f
    }
}
