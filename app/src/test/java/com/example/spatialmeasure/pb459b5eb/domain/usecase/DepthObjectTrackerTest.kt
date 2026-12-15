package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.data.repository.InMemoryMeasurementSessionRepository
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class DepthObjectTrackerTest {
    private val camera = TransformPose(Vec3.UP)
    private val sensor = DepthObjectTracker()
    private val repo = InMemoryMeasurementSessionRepository()
    private val z = .60f
    private val pitch = z * 2 * DepthLens.tanX / DepthLens.width

    private fun objectDepth(dx: Int, distance: Float = z, angle: Double = 0.0): FloatArray {
        val s = kotlin.math.sin(angle)
        val c = kotlin.math.cos(angle)
        return FloatArray(DepthLens.width * DepthLens.height) { i ->
            val x = i % DepthLens.width - 79.5 - dx
            val y = 63.5 - i / DepthLens.width
            if (abs(x*c + y*s) < 13 && abs(y*c - x*s) < 6) distance else 2.6f
        }
    }

    private fun cursor(x: Float, objects: BodyFrame? = null): LiveAimSnapshot {
        val p = Vec3(x, 1f, -z)
        return LiveAimSnapshot(1, InputSource.RIGHT_HAND, InputMethod.TOUCH, 0, point = p,
            link = objects?.contact(p)?.attach(p))
    }

    @Test fun measuredMeshContactCreatesALocalPointAndTheNextFrameMovesIt() {
        val depth = objectDepth(0)
        val objects = sensor.update(depth, camera, 100)
        val aim = PoseSample(TransformPose(Vec3(.04f, 1f, -.59f)), 100)
        val frame = TrackingFrame(Permissions(PermissionState.GRANTED, PermissionState.GRANTED),
            active = true, epoch = 1, rightIndexTip = aim, head = PoseSample(camera,100),
            surfaces = SurfaceAvailability.AVAILABLE, anchors = listOf(DepthMeshUseCase().build(depth,camera,null)!!),
            bodies = objects, depthStartedAt = 100)
        val selected = InputEdgeTriggerUseCase().select(frame,InputMethod.TOUCH,false,100)
        val sample = MeasureAimResolver().resolve(frame,selected,repo.state.value,null)!!
        assertEquals(objects.bodies.keys.single(), sample.link?.id)
        assertTrue(repo.add(sample))
        repo.follow(sensor.update(objectDepth(6),camera,180),1)
        assertEquals(.04f + 6*pitch,repo.state.value.draft.points.single().x,.001f)
    }

    @Test fun rigidLineFollowsTranslationAndRotationAndMotionDoesNotFillUndoStack() {
        val objects = sensor.update(objectDepth(0), camera, 100)
        assertEquals(1, objects.bodies.size)
        repo.add(cursor(-.08f,objects)); repo.add(cursor(.08f,objects))
        val original = repo.state.value.lines.single()
        assertTrue(original.attached)
        val moved = sensor.update(objectDepth(5),camera,180)
        repo.follow(moved,1)
        val a = repo.state.value.lines.single()
        assertEquals(original.start.x + 5 * pitch, a.start.x,.0001f)
        assertEquals(original.length, a.length, .0001f)
        val rotated = sensor.update(objectDepth(6,angle=.32),camera,260)
        repo.follow(rotated,1)
        val b = repo.state.value.lines.single()
        assertTrue(b.end.y - b.start.y > .03f)
        assertEquals(original.length, b.length, .0001f)
        repo.undo()
        assertTrue(repo.state.value.lines.isEmpty())
    }

    @Test fun occlusionAmbiguityAndLargeJumpsFreezeAndCameraMotionDoesNotMoveWorldPoints() {
        val objects = sensor.update(objectDepth(0),camera,100)
        repo.add(cursor(-.08f,objects)); repo.add(cursor(.08f,objects))
        val original = repo.state.value.lines.single()
        repo.follow(sensor.update(objectDepth(-3), TransformPose(Vec3.UP + Vec3.RIGHT * (3*pitch)),180),1)
        assertEquals(original.start.x,repo.state.value.lines.single().start.x,.0001f)
        repo.follow(sensor.update(FloatArray(160*128) { 1.5f },camera,260),1)
        assertEquals(original.start.x,repo.state.value.lines.single().start.x,.0001f)
        repo.follow(sensor.update(objectDepth(37),camera,340),1)
        assertEquals(original.start.x,repo.state.value.lines.single().start.x,.0001f)
        val after = sensor.update(objectDepth(4),camera,1500)
        assertNull(after.locate(original.startLink))
        repo.follow(after,1)
        assertEquals(original.start.x,repo.state.value.lines.single().start.x,.0001f)
    }

    @Test fun explicitBindAndDetachRespectLockedPointAndActiveEdit() {
        repo.add(cursor(-.07f));repo.add(cursor(.07f))
        val before = repo.state.value.lines.single()
        assertTrue(repo.toggleLock(before,true))
        val initial = sensor.update(objectDepth(0),camera,100)
        assertTrue(repo.toggleBinding(before.ink,initial,1))
        val moved = sensor.update(objectDepth(4),camera,180)
        repo.follow(moved,1,before.ink)
        assertEquals(before.end,repo.state.value.lines.single().end)
        repo.follow(moved,1)
        val bound = repo.state.value.lines.single()
        assertEquals(before.start,bound.start)
        assertEquals(before.end.x + 4*pitch,bound.end.x,.0001f)
        assertTrue(repo.toggleBinding(before.ink,null,1))
        repo.follow(sensor.update(objectDepth(8),camera,260),1)
        assertFalse(repo.state.value.lines.single().attached)
        assertEquals(bound.end,repo.state.value.lines.single().end)
    }
}
