package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class RulerGeometryUseCaseTest {
    private val ruler = RulerGeometryUseCase()
    private val a = Vec3(0f, 1f, -1f)
    private val head = TransformPose(Vec3.UP)
    private val line = Span(LineInk.MINT, a, a + Vec3.RIGHT, 4)
    private val frame = MeasureSceneFrame(head = head, epoch = 4, lines = listOf(line))

    @Test fun metreLineIsUnmarkedWithTwoHandlesAndOneCenteredValue() {
        val layout = ruler(frame)
        val marks = layout.marks.filter { it.ink != null }
        assertEquals(3, marks.size)
        assertEquals(2, marks.count { it.kind == RulerGeometryUseCase.Kind.ENDPOINT })
        val edge = marks.single { it.kind == RulerGeometryUseCase.Kind.EDGE }.pose
        assertEquals(a + Vec3.RIGHT * .5f, edge.position)
        assertEquals(edge.position, layout.labels.single().center)
        assertEquals(1f, edge.scale.x, 1e-6f)
    }
    @Test fun worldEndpointsDoNotMoveWithHeadOrUnits() {
        val b = a + Vec3(-.3f, .5f, .4f)
        val view = frame.copy(lines = listOf(line.copy(end = b)), unit = MeasureUnit.FT,
            head = TransformPose(Vec3(1f, 2f, 0f)))
        val p = ruler(view).marks.single { it.kind == RulerGeometryUseCase.Kind.EDGE }.pose
        val offset = p.rotation.rotate(Vec3.RIGHT) * (p.scale.x / 2)
        assertTrue((p.position - offset).distanceTo(a) < 1e-6f)
        assertTrue((p.position + offset).distanceTo(b) < 1e-6f)
    }
    @Test fun intersectingLinesKeepLabelsOnTheirOwnLineAndSeparate() {
        val center = a + Vec3.RIGHT * .5f
        val cross = Span(LineInk.TANGERINE, center - Vec3.UP, center + Vec3.UP, 4)
        val layout = ruler(frame.copy(lines = listOf(line, cross)))
        assertEquals(2, layout.labels.size)
        assertEquals(center, layout.labels.first().center)
        assertEquals(LineInk.TANGERINE, layout.labels.last().ink)
        val label = layout.labels.last().center
        assertEquals(center.x, label.x, .0001f)
        assertTrue(label.distanceTo(center) > .1f)
        assertTrue(label.y in cross.start.y..cross.end.y)
    }
    @Test fun fullPaletteKeepsEveryLabelAndBothHandlesWhenAnEndpointIsActive() {
        val lines = LineInk.entries.mapIndexed { i, ink ->
            val left = a + Vec3.UP * (i * .2f)
            Span(ink, left, left + Vec3.RIGHT * .55f, frame.epoch)
        }
        val target = lines.last()
        val layout = ruler(frame.copy(lines = lines, nextInk = null, handle = Handle(target.ink, false)))
        assertEquals(8, layout.labels.size)
        for (span in lines) {
            val marks = layout.marks.filter { it.ink == span.ink }
            assertEquals(1, marks.count { it.kind == RulerGeometryUseCase.Kind.EDGE })
            assertEquals(listOf(span.start, span.end),
                marks.filter { it.kind == RulerGeometryUseCase.Kind.ENDPOINT }.map { it.pose.position })
            val center = layout.labels.single { it.ink == span.ink }.center
            assertEquals(span.start.y, center.y, 1e-6f)
            assertTrue(center.x in span.start.x..span.end.x)
            assertEquals(span == target, marks.any { it.kind == RulerGeometryUseCase.Kind.RING })
        }
    }

    @Test fun previewCoexistsWithLockedSpanAndCannotSurviveWrongEpoch() {
        val cursor = LiveAimSnapshot(4, InputSource.RIGHT_HAND, InputMethod.TOUCH, 0,
            point = a + Vec3.UP)
        val preview = frame.copy(points = listOf(a), aim = cursor, nextInk = LineInk.GOLD)
        assertEquals(setOf(LineInk.MINT, LineInk.GOLD), ruler(preview).labels.map { it.ink }.toSet())
        assertTrue(ruler(preview.copy(head = null)).marks.isEmpty())
        assertTrue(ruler(frame.copy(epoch = 5)).labels.isEmpty())
    }
}
