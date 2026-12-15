package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.data.repository.InMemoryMeasurementSessionRepository
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class LineEditingUseCaseTest {
    private val edit = LineEditingUseCase()
    private val repo = InMemoryMeasurementSessionRepository()
    @Test fun remoteSelectionRejectsExpiredMissingOrWrongEpochDataAndHandlesBehindEyes() {
        val pose = PoseSample(TransformPose(Vec3.UP),100)
        val f = TrackingFrame(active = true, epoch = 3, head = pose, gaze = pose,
            permissions = Permissions(eye = PermissionState.GRANTED))
        val s = Span(LineInk.GOLD,Vec3.UP + Vec3.FORWARD,Vec3.UP + Vec3.RIGHT,3)
        val list = listOf(s)
        assertEquals(Handle(LineInk.GOLD,true),edit.gaze(list,f,100))
        assertNull(edit.gaze(list,f.copy(epoch=4),100))
        assertNull(edit.gaze(list,f.copy(gaze=null),100))
        assertNull(edit.gaze(list,f.copy(permissions=Permissions()),100))
        assertNull(edit.gaze(list,f.copy(head=pose.copy(atMs=270)),270))
        assertNull(edit.gaze(listOf(s.copy(start=Vec3.UP - Vec3.FORWARD)),f,100))
        val closer = s.copy(ink=LineInk.MINT,start=Vec3.UP + Vec3.FORWARD * .5f)
        assertEquals(Handle(LineInk.MINT,true),edit.gaze(listOf(s,closer),f,100))
    }

    @Test fun shortOrDuplicateStrokeDoesNotConsumeColorOrUndoHistory() {
        val first = Span(LineInk.MINT,Vec3.UP,Vec3.UP + Vec3.RIGHT,5)
        assertFalse(repo.addLine(first.copy(end = Vec3.UP + Vec3.RIGHT * .004f)))
        assertFalse(repo.state.value.canUndoLine)
        assertTrue(repo.addLine(first))
        assertFalse(repo.addLine(first))
        assertEquals(listOf(first),repo.state.value.lines)
        repo.undo()
        assertFalse(repo.state.value.hasContent)
    }
    private fun cursor(p: Vec3) = LiveAimSnapshot(1, InputSource.RIGHT_HAND, InputMethod.TOUCH, 15, point = p)
    private fun pair(x: Float) {
        assertTrue(repo.add(cursor(Vec3.RIGHT * x)))
        assertTrue(repo.add(cursor(Vec3.RIGHT * x + Vec3.UP)))
    }
    @Test fun allColorsUsedOnceAndUndoRestoresUniqueSlots() {
        repo.settings { it.copy(nextInk = LineInk.GOLD) }
        repeat(8) { pair(it.toFloat()) }
        val full = repo.state.value.lines
        assertEquals(LineInk.GOLD, full.first().ink)
        assertEquals(8, full.map { it.ink }.distinct().size)
        assertFalse(repo.add(cursor(Vec3.RIGHT)))
        repo.removeLine(LineInk.GOLD)
        assertEquals(LineInk.GOLD, repo.state.value.availableInk)
        repo.undo()
        assertEquals(full, repo.state.value.lines)
        repo.undo()
        assertEquals(full.dropLast(1), repo.state.value.lines)
        repo.clear()
        repo.undo()
        assertTrue(repo.state.value.lines.isEmpty())
    }

    @Test fun pickEitherEndpointAndMoveOneWithoutAffectingOtherLines() {
        pair(0f)
        pair(2f)
        val (a, b) = repo.state.value.lines
        assertEquals(Handle(a.ink, true), edit.closest(listOf(a,b), cursor(Vec3.RIGHT * .015f)))
        assertEquals(Handle(b.ink, false), edit.closest(listOf(a,b), cursor(b.end)))
        assertNull(edit.closest(listOf(a,b), cursor(Vec3.RIGHT)))
        assertNull(edit.move(a, false, a.start))
        val changed = edit.move(a, true, Vec3.RIGHT * .2f)!!
        assertTrue(repo.moveLine(a, changed))
        assertFalse(repo.moveLine(a, changed))
        assertEquals(listOf(changed,b), repo.state.value.lines)
        assertEquals(a.end, changed.end)
        repo.undo()
        assertEquals(listOf(a,b), repo.state.value.lines)
    }

    @Test fun neverMixMeasurementsAfterRelocalization() {
        pair(0f)
        repo.archivePreviousEpoch(2)
        assertTrue(repo.state.value.lines.isEmpty())
        assertFalse(repo.state.value.canUndoLine)
        assertEquals(1f,(repo.state.value.history.single().readout as MeasureReadout.Distance).metres,0f)
    }

    @Test fun closestFiniteTriangleIncludesEdgesHysteresisAndFreeSpace() {
        val caster = SpatialRaycasterUseCase()
        val desk = AnchorMeshSnapshot("desk", SurfaceSource.MESH, TransformPose(Vec3.UP),
            listOf(Vec3.ZERO, Vec3.RIGHT, Vec3.FORWARD), listOf(0, 1, 2))
        val surfaces = listOf(caster.prepare(desk)!!)
        fun project(p: Vec3, retained: String? = null) = caster.nearestSurface(p, surfaces, retained)?.point
        assertEquals(Vec3(.2f, 1f, -.1f), project(Vec3(.2f, 1.02f, -.1f)))
        assertNull(project(Vec3(.2f, 1.03f, -.1f)))
        assertNotNull(project(Vec3(.2f, 1.03f, -.1f), "desk"))
        assertNull(project(Vec3(.2f, 1.04f, -.1f), "desk"))
        assertEquals(0f, project(Vec3(-.01f, 1f, -.1f))!!.x, .00001f)
        assertNull(project(Vec3(.9f, 1f, -.8f)))
    }
}
