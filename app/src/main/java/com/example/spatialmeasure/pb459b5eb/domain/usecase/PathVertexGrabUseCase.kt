package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*

/** A corner belongs to one draft or one saved path, never to two independent edges. */
internal class PathVertexGrabUseCase {
    data class Target(val key: PathVertex, val points: List<Vec3>, val remote: Boolean) {
        val point get() = points[key.index]
    }
    private data class Grip(val hand: PinchHand, val origin: Vec3, val gain: Float, var at: Long,
        val edit: VertexEdit, val center: Boolean)
    private var grip: Grip? = null
    val busy get() = grip != null
    val selected get() = grip?.edit?.vertex
    var preview: MeasurementSession? = null
        private set
    private var pending: VertexEdit? = null
    private val calc = MeasurementCalculatorUseCase()

    fun reset() {
        grip = null
        preview = null
        pending = null
    }

    fun valid(frame: TrackingFrame, now: Long, mode: MeasureMode): Boolean {
        val g = grip ?: return true
        return frame.active && frame.epoch == g.edit.epoch && mode == g.edit.mode &&
            frame.permissions.hand == PermissionState.GRANTED && !frame.handProviderDenied &&
            frame.head?.fresh(now) == true && now - g.at in 0..165
    }

    /** Physical contact wins. Keep the left shutter free for adding a point at
     * the right cursor; only a left fingertip actually touching a vertex grabs it. */
    fun pick(frame: TrackingFrame, now: Long, session: MeasurementSession, visible: List<CompletedPath>,
        tip: Vec3?, allowGaze: Boolean): Target? {
        if (session.settings.mode == MeasureMode.DISTANCE || !frame.active) return null
        val head = frame.head?.takeIf { it.fresh(now) }?.pose ?: return null
        val gaze = frame.gaze?.takeIf { allowGaze && it.fresh(now) &&
            frame.permissions.eye == PermissionState.GRANTED &&
            it.pose.position.distanceTo(head.position) < .2f }?.pose
        val ray = gaze?.rotation?.rotate(Vec3.FORWARD)
        var best: Target? = null
        var distance = .034f
        var angle = Float.POSITIVE_INFINITY
        fun consider(id: Long?, points: List<Vec3>) {
            for ((index,p) in points.withIndex()) {
                val d = tip?.distanceTo(p) ?: Float.POSITIVE_INFINITY
                if (d < distance) {
                    distance = d
                    best = Target(PathVertex(id,index),points,false)
                }
                if (best?.remote == false || ray == null) continue
                val v = p - gaze.position
                val along = v.dot(ray)
                if (along < .09f) continue
                val miss = (v-ray*along).length()
                val score = miss/along + along*.0005f
                if (score < angle && miss <= .006f + .046f*along) {
                    angle = score
                    best = Target(PathVertex(id,index),points,true)
                }
            }
        }
        if (session.draft.epoch == frame.epoch) consider(null,session.draft.points)
        for ((_,saved) in visible) if (saved.epoch == frame.epoch && saved.mode == session.settings.mode)
            consider(saved.id,saved.points)
        return best
    }

    fun begin(target: Target, s: PinchSample, head: Vec3, mode: MeasureMode): Boolean {
        val center = s.pinchCenter?.takeIf { it.isFinite() }
        val origin = center ?: s.ownTip?.takeIf { it.isFinite() } ?: return false
        val gain = if (target.remote)
            (head.distanceTo(target.point) / head.distanceTo(origin).coerceAtLeast(.24f)).coerceIn(1f,2.8f) else 1f
        reset()
        grip = Grip(s.hand,origin,gain,s.atMs,
            VertexEdit(target.key,s.epoch,mode,target.points,target.point),center != null)
        return true
    }

    /** Only a real open event commits. The opening index cannot move the corner. */
    fun sample(s: PinchSample, phase: InputEdgeTriggerUseCase.Phase, session: MeasurementSession): VertexEdit? {
        val g = grip ?: return null
        if (s.hand != g.hand) return null
        if (phase == InputEdgeTriggerUseCase.Phase.LOST || s.epoch != g.edit.epoch ||
            s.atMs-g.at !in 0..165 || session.settings.mode != g.edit.mode) {
            reset()
            return null
        }
        if (phase == InputEdgeTriggerUseCase.Phase.RELEASED) {
            val result = pending
            reset()
            return result
        }
        if (s.gripPhase() != GripPhase.CLOSED) return null
        val center = (if (g.center) s.pinchCenter else s.ownTip)?.takeIf { it.isFinite() } ?: return null
        val delta = center-g.origin
        g.at = s.atMs
        val edit = g.edit.copy(position = g.edit.position + delta*g.gain)
        if (edit == pending) return null
        preview = if (delta.length() < .005f) null else applyEdit(session,edit,calc)
        pending = edit.takeIf { preview != null }
        return null
    }

    companion object {
        /** Preview and commit share validation. An obsolete selection can never
         * edit a differently numbered record, even if its colour was reused. */
        fun applyEdit(session: MeasurementSession, edit: VertexEdit,
            calc: MeasurementCalculatorUseCase = MeasurementCalculatorUseCase()): MeasurementSession? {
            val mode = edit.mode
            if (mode == MeasureMode.DISTANCE || session.settings.mode != mode || !edit.position.isFinite()) return null
            val key = edit.vertex
            val saved = if (key.recordId == null) null else {
                session.history.firstOrNull {
                    it.id == key.recordId && it.mode == mode && it.epoch == edit.epoch
                } ?: return null
            }
            if (saved == null && session.draft.epoch != edit.epoch) return null
            val points = saved?.points ?: session.draft.points
            if (key.index !in points.indices || points != edit.original) return null
            val old = points[key.index]
            val normal = if (mode == MeasureMode.AREA && points.size >= 3)
                ((saved?.readout ?: calc(mode,points).readout) as? MeasureReadout.Area)?.normal else null
            val position = if (normal == null) edit.position else
                edit.position - normal * (edit.position-old).dot(normal)
            if (position.distanceTo(old) < .001f || points.indices.any {
                    it != key.index && points[it].distanceTo(position) < EndpointSnapUseCase.DUPLICATE_M }) return null
            val changed = points.toMutableList().also { it[key.index] = position }
            if (saved == null) {
                val draft = session.draft.copy(points=changed)
                return session.copy(drafts=session.drafts + (mode to draft))
            }
            val value = calc(mode,changed).readout ?: return null
            val updated = saved.copy(points=changed,readout=value)
            return session.copy(history=session.history.map { if (it.id == saved.id) updated else it })
        }
    }
}
