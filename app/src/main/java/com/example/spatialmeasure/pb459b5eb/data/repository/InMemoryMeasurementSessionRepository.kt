package com.example.spatialmeasure.pb459b5eb.data.repository

import com.example.spatialmeasure.pb459b5eb.domain.model.LiveAimSnapshot
import com.example.spatialmeasure.pb459b5eb.domain.model.Span
import com.example.spatialmeasure.pb459b5eb.domain.model.LineInk
import com.example.spatialmeasure.pb459b5eb.domain.model.Vec3
import com.example.spatialmeasure.pb459b5eb.domain.model.VertexEdit
import com.example.spatialmeasure.pb459b5eb.domain.usecase.PathVertexGrabUseCase
import com.example.spatialmeasure.pb459b5eb.domain.usecase.AreaBoundaryUseCase
import com.example.spatialmeasure.pb459b5eb.domain.model.BodyFrame
import com.example.spatialmeasure.pb459b5eb.domain.model.BodyMatch
import com.example.spatialmeasure.pb459b5eb.domain.model.BodyLink
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasureMode
import com.example.spatialmeasure.pb459b5eb.domain.usecase.MeasurementCalculatorUseCase
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasureDraft
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasureReadout
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasurementSession
import com.example.spatialmeasure.pb459b5eb.domain.model.SavedMeasurement
import com.example.spatialmeasure.pb459b5eb.domain.model.SessionSettings
import com.example.spatialmeasure.pb459b5eb.domain.usecase.EndpointSnapUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class InMemoryMeasurementSessionRepository : MeasurementSessionRepository {
    private val session = MutableStateFlow(MeasurementSession())
    override val state = session.asStateFlow()
    private var nextId = 1L
    private val undoLines = ArrayDeque<List<Span>>()
    private data class PathStep(val epoch: Long, val draft: MeasureDraft?, val recordId: Long?,
        val previous: SavedMeasurement?)
    private val pathSteps = mutableMapOf<MeasureMode, ArrayDeque<PathStep>>()

    private fun rememberPath(current: MeasurementSession, epoch: Long, recordId: Long? = null) {
        val mode = current.settings.mode
        if (mode == MeasureMode.DISTANCE) return
        val steps = pathSteps.getOrPut(mode) { ArrayDeque() }
        if (steps.size >= 64) steps.removeFirst()
        steps.addLast(PathStep(epoch,current.drafts[mode],recordId,
            recordId?.let { id -> current.history.find { it.id == id } }))
    }

    @Synchronized
    override fun moveVertex(edit: VertexEdit): Boolean {
        val current = session.value
        val updated = PathVertexGrabUseCase.applyEdit(current,edit) ?: return false
        rememberPath(current,edit.epoch,edit.vertex.recordId)
        session.value = updated
        return true
    }

    private fun replaceLines(current: MeasurementSession, next: List<Span>, nextInk: LineInk? = null) {
        if (undoLines.size >= 64) undoLines.removeFirst()
        undoLines.addLast(current.lines)
        session.value = current.copy(lines = next, canUndoLine = true,
            settings = current.settings.copy(nextInk = nextInk ?: current.settings.nextInk))
    }

    @Synchronized
    override fun settings(change: (SessionSettings) -> SessionSettings) {
        session.value = session.value.let { it.copy(settings = change(it.settings)) }
    }

    @Synchronized
    override fun add(aim: LiveAimSnapshot): Boolean {
        val input = aim.point?.takeIf { it.isFinite() } ?: return false
        val current = session.value
        val draft = current.draft
        val mode = current.settings.mode
        // A pinch may have added the third corner since this aim was sampled.
        val point = if (mode == MeasureMode.AREA) AreaBoundaryUseCase.align(draft.points,input) else input
        if (aim.duplicate || aim.closesArea || draft.epoch != null && draft.epoch != aim.epoch ||
            draft.points.size >= mode.maxPoints ||
            draft.points.any { it.distanceTo(point) < EndpointSnapUseCase.DUPLICATE_M }
        ) return false
        if (mode == MeasureMode.DISTANCE) {
            val ink = current.availableInk ?: return false
            if (draft.points.size == 1) {
                val line = Span(ink, draft.points.first(), point, aim.epoch, startLocked = draft.startLocked,
                    startLink = draft.startLink.takeUnless { draft.startLocked }, endLink = aim.link)
                appendLine(current.copy(drafts = current.drafts - mode),line)
                return true
            }
        }
        rememberPath(current,aim.epoch)
        session.value = current.copy(drafts = current.drafts + (mode to MeasureDraft(draft.points + point, aim.epoch,
            startLink = aim.link.takeIf { mode == MeasureMode.DISTANCE })))
        return true
    }

    @Synchronized
    override fun moveLine(original: Span, replacement: Span): Boolean {
        val current = session.value
        if (original !in current.lines || original.ink != replacement.ink || original.epoch != replacement.epoch ||
            original.startLocked != replacement.startLocked || original.endLocked != replacement.endLocked ||
            original.startLocked && original.start != replacement.start ||
            original.endLocked && original.end != replacement.end ||
            !replacement.start.isFinite() || !replacement.end.isFinite() ||
            replacement.length < EndpointSnapUseCase.DUPLICATE_M || original == replacement) return false
        replaceLines(current, current.lines.map { if (it == original) replacement else it })
        return true
    }

    /** Sensor motion is not a user edit. Keep the undo history and any active grab intact. */
    @Synchronized
    override fun follow(frame: BodyFrame, epoch: Long, skip: LineInk?) {
        val current = session.value
        fun acquired(link: BodyLink?, p: Vec3): BodyLink? {
            if (link == null || link.id != 0L) return link
            if (frame.at > link.seekUntil) return null
            return frame.contact(p)?.attach(p) ?: link
        }
        val next = current.lines.map { line ->
            if (line.epoch != epoch || line.ink == skip ||
                line.startLink == null && line.endLink == null) return@map line
            val a = if (line.startLocked) null else acquired(line.startLink, line.start)
            val b = if (line.endLocked) null else acquired(line.endLink, line.end)
            val p = frame.locate(a) ?: line.start
            val q = frame.locate(b) ?: line.end
            if (!p.isFinite() || !q.isFinite() || p.distanceTo(q) < EndpointSnapUseCase.DUPLICATE_M) line
            else line.copy(start = p, end = q, startLink = a, endLink = b)
        }
        val start = current.drafts[MeasureMode.DISTANCE]
        var drafts = current.drafts
        if (start != null && start.epoch == epoch && !start.startLocked && start.startLink != null &&
            start.points.size == 1 && skip != current.availableInk) {
            val point = start.points.first()
            val link = acquired(start.startLink, point)
            val new = start.copy(points = listOf(frame.locate(link) ?: point), startLink = link)
            if (new != start) drafts = drafts + (MeasureMode.DISTANCE to new)
        }
        if (next != current.lines || drafts !== current.drafts) session.value = current.copy(lines = next, drafts = drafts)
    }

    /** An explicit whole-line binding uses ONE rigid body and only one undo step. */
    @Synchronized
    override fun toggleBinding(ink: LineInk, frame: BodyFrame?, epoch: Long, match: BodyMatch?): Boolean {
        val current = session.value
        val line = current.lines.find { it.ink == ink && it.epoch == epoch } ?: return false
        val updated = if (line.attached) {
            if (match != null) return false
            line.copy(startLink = null, endLink = null)
        } else {
            if (frame == null || line.startLocked && line.endLocked) return false
            val selected = match ?: frame.match(line) ?: return false
            val body = frame.bodies[selected.body.id]?.takeIf { it == selected.body } ?: return false
            val shift = selected.correction
            if (!shift.isFinite() || shift.length() > .111f) return false
            val a = if (line.startLocked) line.start else line.start + shift
            val b = if (line.endLocked) line.end else line.end + shift
            if (a.distanceTo(b) < EndpointSnapUseCase.DUPLICATE_M) return false
            line.copy(start = a, end = b,
                startLink = if (line.startLocked) null else body.attach(a),
                endLink = if (line.endLocked) null else body.attach(b))
        }
        replaceLines(current, current.lines.map { if (it == line) updated else it })
        return true
    }

    @Synchronized
    override fun toggleLock(line: Span, first: Boolean): Boolean {
        val current = session.value
        if (line !in current.lines || current.settings.mode != MeasureMode.DISTANCE) return false
        replaceLines(current, current.lines.map { if (it == line) it.toggleLock(first) else it })
        return true
    }

    @Synchronized
    override fun addLine(line: Span): Boolean {
        val current = session.value
        if (current.settings.mode != MeasureMode.DISTANCE || current.draft.points.isNotEmpty() ||
            line.ink != current.availableInk || !line.start.isFinite() || !line.end.isFinite() ||
            line.length < EndpointSnapUseCase.DUPLICATE_M) return false
        appendLine(current,line)
        return true
    }

    private fun appendLine(current: MeasurementSession, line: Span) {
        val next = current.lines + line
        replaceLines(current, next, LineInk.entries.firstOrNull { color -> next.none { it.ink == color } })
    }

    @Synchronized
    override fun removeLine(ink: LineInk) {
        val current = session.value
        if (current.lines.any { it.ink == ink })
            replaceLines(current, current.lines.filterNot { it.ink == ink }, ink)
    }

    @Synchronized
    override fun archivePreviousEpoch(epoch: Long) {
        pathSteps.clear()
        val current = session.value
        if (current.lines.none { it.epoch != epoch } && !current.canUndoLine) return
        val calculator = MeasurementCalculatorUseCase()
        val archived = current.lines.filter { it.epoch != epoch }.map { line ->
            val points = listOf(line.start, line.end)
            SavedMeasurement(nextId++, MeasureMode.DISTANCE, points, line.epoch,
                requireNotNull(calculator(MeasureMode.DISTANCE, points).readout))
        }
        undoLines.clear()
        session.value = current.copy(history = archived + current.history,
            lines = current.lines.filter { it.epoch == epoch }, canUndoLine = false)
    }

    @Synchronized
    override fun undo(epoch: Long?) {
        val current = session.value
        val mode = current.settings.mode
        val steps = pathSteps[mode]
        val step = steps?.lastOrNull()
        if (step != null && (epoch == null || epoch == step.epoch)) {
            steps.removeLast()
            val drafts = if (step.draft == null) current.drafts - mode else current.drafts + (mode to step.draft)
            val history = when {
                step.recordId == null -> current.history
                step.previous == null -> current.history.filterNot { it.id == step.recordId }
                else -> current.history.map { if (it.id == step.recordId) step.previous else it }
            }
            session.value = current.copy(drafts=drafts,history=history)
            return
        }
        if (current.draft.points.isEmpty()) {
            if (mode == MeasureMode.DISTANCE && undoLines.isNotEmpty()) {
                val restored = undoLines.removeLast()
                val free = current.lines.firstOrNull { line -> restored.none { it.ink == line.ink } }?.ink
                session.value = current.copy(lines = restored, canUndoLine = undoLines.isNotEmpty(),
                    settings = current.settings.copy(nextInk = free ?: current.settings.nextInk))
            } else if (mode != MeasureMode.DISTANCE && epoch != null) {
                // Undo Finish first. Reopen the newest path without leaving a
                // duplicate history record or bringing back a previous Stage.
                val saved = current.history.firstOrNull { it.mode == mode && it.epoch == epoch } ?: return
                session.value = current.copy(history = current.history - saved,
                    drafts = current.drafts + (mode to MeasureDraft(saved.points,epoch)))
            }
            return
        }
        val next = current.draft.points.dropLast(1)
        val drafts = if (next.isEmpty()) current.drafts - mode
            else current.drafts + (mode to current.draft.copy(points = next))
        session.value = current.copy(drafts = drafts)
    }

    @Synchronized
    override fun save(epoch: Long, readout: MeasureReadout): Boolean {
        val current = session.value
        val mode = current.settings.mode
        val draft = current.draft
        if (draft.epoch != epoch || draft.points.isEmpty()) return false
        val saved = SavedMeasurement(nextId++, mode, draft.points.toList(), epoch, readout)
        rememberPath(current,epoch,saved.id)
        session.value = current.copy(drafts = current.drafts - mode, history = listOf(saved) + current.history)
        return true
    }

    @Synchronized
    override fun clear() {
        pathSteps.clear()
        undoLines.clear()
        nextId = 1L
        session.value = MeasurementSession(settings = session.value.settings)
    }
}
