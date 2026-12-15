package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*

/**
 * Physical contact wins over gaze. Both are sampled before the drag and never steer it.
 * Motion is relative to the closed pinch, never the extended index.
 * The two ends share one immutable baseline so a two-hand gesture is one undo.
 */
internal class EndpointGrabUseCase(private val editing: LineEditingUseCase) {
    private data class Contact(val handle: Handle, val point: Vec3, val at: Long, val distance: Float)
    private class Hand {
        var armed = false
        var last = -1000L
        var contact: Contact? = null
    }
    private data class Grip(
        val handle: Handle, val center: Vec3, val endpoint: Vec3, val began: Long, val gain: Float, val distant: Boolean,
        var last: Vec3 = center, var at: Long = began, var released: Boolean = false,
        var moved: Boolean = false, var mayLock: Boolean = true,
    )
    data class Move(val first: Boolean, val point: Vec3, val released: Boolean)
    data class FrozenEnd(val first: Boolean, val point: Vec3, val link: BodyLink?)
    data class Motion(val original: Span, val moves: List<Move>, val finish: Boolean, val lock: Handle?) {
        fun project(frozen: FrozenEnd?, resolve: (Vec3) -> LiveAimSnapshot?): Span {
            var line = original
            for (move in moves) {
                // Once a hand has let go, a changing depth map must not steer that end.
                if (move.released && frozen != null && frozen.first == move.first) {
                    line = line.moving(move.first,frozen.point,frozen.link)
                    continue
                }
                val hit = resolve(move.point)
                line = line.moving(move.first, hit?.point ?: move.point, hit?.link)
            }
            // Check the pair together. Testing against the old opposite end would
            // reject a valid simultaneous translation of a short line.
            return line.takeIf { it.start.isFinite() && it.end.isFinite() &&
                it.length >= EndpointSnapUseCase.DUPLICATE_M } ?: original
        }
    }

    private val hands = PinchHand.entries.associateWith { Hand() }
    private val grips = linkedMapOf<PinchHand, Grip>()
    var original: Span? = null
        private set
    var frozen: FrozenEnd? = null
        private set
    val busy get() = original != null
    val count get() = grips.values.count { !it.released }
    fun held(hand: PinchHand) = grips[hand]?.takeUnless { it.released }?.handle
    fun remote(hand: PinchHand) = grips[hand]?.distant == true
    fun near(hand: PinchHand, now: Long) = hands.getValue(hand).contact
        ?.takeIf { now - it.at in 0..CONTACT_MS }?.handle

    fun reset() {
        original = null
        frozen = null
        grips.clear()
        for (h in hands.values) { h.armed = false; h.contact = null; h.last = -1000L }
    }

    /** Return true when the press belongs to an existing endpoint, including its release. */
    fun sample(s: PinchSample, lines: List<Span>, canStart: Boolean,
        focus: Handle? = null, head: Vec3? = null): Boolean {
        val h = hands.getValue(s.hand)
        val at = s.atMs
        if (at < h.last) return busy
        if (at - h.last > LOSS_MS) { h.armed = false; h.contact = null }
        if (s.value != null || s.fingerGapM != null) h.last = at
        val phase = s.gripPhase()
        val center = s.pinchCenter?.takeIf { it.isFinite() }
        val g = grips[s.hand]
        if (g != null) {
            if (g.released) return true
            if (at - g.at > LOSS_MS || s.epoch != original?.epoch) {
                grips.remove(s.hand)
            } else if (phase == GripPhase.OPEN) {
                // The opening finger moves away from the thumb. Do not sample that jump.
                g.released = true
            } else if (center != null && phase == GripPhase.CLOSED) {
                if (center.distanceTo(g.last) > .19f) {
                    grips.remove(s.hand)
                    return true
                }
                g.at = at
                g.last = center
                val travel = center.distanceTo(g.center)
                if (travel >= .007f) {
                    g.moved = true
                    if (original?.locked(g.handle.first) != true || travel > .016f) g.mayLock = false
                }
            }
            return true
        }
        if (phase == GripPhase.OPEN) h.armed = true
        if (!canStart || !h.armed || busy && count == 0) {
            h.contact = null
            if (phase == GripPhase.CLOSED) h.armed = false
            return busy
        }
        val tip = s.ownTip?.takeIf { it.isFinite() }
        // Retain the closest touch through the curl, not a different endpoint that
        // happens to be nearer to the bent fingertip at the instant of the pinch.
        val recent = h.contact?.takeIf { at - it.at in 0..CONTACT_MS }
        val handle = tip?.let { editing.closest(lines,it,s.epoch,.045f) }
        val line = lines.firstOrNull { it.ink == handle?.ink }
        if (handle != null && line != null) {
            val point = if (handle.first) line.start else line.end
            val d = point.distanceTo(tip)
            h.contact = if (recent == null || d <= recent.distance + .002f)
                Contact(handle,point,at,d) else recent
        } else h.contact = recent?.takeUnless {
            phase == GripPhase.OPEN && tip != null && tip.distanceTo(it.point) > .075f &&
                (s.fingerGapM ?: 0f) > .055f
        }
        if (phase != GripPhase.CLOSED || center == null) return busy
        h.armed = false
        val touch = h.contact?.takeIf { center.distanceTo(it.point) <= .14f }
        h.contact = null
        val target = touch?.handle ?: focus ?: return busy
        val source = lines.find { it.ink == target.ink && it.epoch == s.epoch } ?: return busy
        if (busy && original != source || grips.values.any { it.handle == target }) return true
        val endpoint = if (target.first) source.start else source.end
        val gain = if (touch != null || head == null) 1f else
            (head.distanceTo(endpoint) / head.distanceTo(center).coerceAtLeast(.24f)).coerceIn(1f,2.8f)
        original = source
        grips[s.hand] = Grip(target,center,endpoint,at,gain,touch == null)
        if (grips.size > 1) grips.values.forEach { it.mayLock = false }
        return true
    }

    fun progress(now: Long): Float = grips.values.singleOrNull()?.takeIf { it.mayLock && !it.released }
        ?.let { ((now - it.began).toFloat() / LOCK_MS).coerceIn(0f,1f) } ?: 0f

    /** No position is committed when a hand disappears instead of opening. */
    fun motion(now: Long, looking: (Vec3) -> Boolean): Motion? {
        val line = original ?: return null
        grips.entries.removeAll { !it.value.released && now - it.value.at > LOSS_MS }
        var lock: Handle? = null
        val moves = mutableListOf<Move>()
        for (g in grips.values) {
            if (g.mayLock && !looking(g.endpoint)) g.mayLock = false
            if (g.mayLock && !g.released && now - g.began >= LOCK_MS) lock = g.handle
            if (g.moved && !line.locked(g.handle.first) && g.last.distanceTo(g.center) >= .003f)
                moves += Move(g.handle.first,g.endpoint + (g.last - g.center) * g.gain,g.released)
        }
        return Motion(line,moves,count == 0,lock)
    }

    fun rememberRelease(motion: Motion, projected: Span) {
        if (motion.finish || frozen != null) return
        val end = motion.moves.firstOrNull { it.released } ?: return
        frozen = if (end.first) FrozenEnd(true,projected.start,projected.startLink)
            else FrozenEnd(false,projected.end,projected.endLink)
    }

    companion object {
        private const val CONTACT_MS = 300L
        private const val LOSS_MS = 165L
        const val LOCK_MS = 720L
    }
}
