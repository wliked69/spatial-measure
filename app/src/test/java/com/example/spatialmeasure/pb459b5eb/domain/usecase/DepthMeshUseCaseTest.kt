package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class DepthMeshUseCaseTest {
    private val width = DepthMeshUseCase.WIDTH
    private val height = DepthMeshUseCase.HEIGHT
    private val mesh = DepthMeshUseCase()
    private val raycaster = SpatialRaycasterUseCase()
    private val head = TransformPose(Vec3.UP)
    private val ray = Ray3(head.position, Vec3.FORWARD)
    private fun flat(z: Float) = FloatArray(width * height) { z }

    @Test fun replacesMovingSurfaceAndUsesWorldScaleAndHeadOrientation() {
        for (z in listOf(.46f, .74f, 1.6f)) {
            val m = mesh.build(flat(z), head, Vec3.FORWARD)!!
            assertEquals(SurfaceSource.DEPTH, m.source)
            assertEquals(z, raycaster(ray, listOf(m))!!.distanceM, .0001f)
            assertTrue(m.indices.size <= 40*40*6)
        }
        val pose = TransformPose(Vec3(2f, 1f, 4f), Quat4.fromTo(Vec3.FORWARD, Vec3.RIGHT))
        val right = mesh.build(flat(.65f), pose, Vec3.RIGHT)!!
        val hit = raycaster(Ray3(pose.position, Vec3.RIGHT), listOf(right))!!
        assertEquals(2.65f, hit.point.x, .0001f)
    }

    @Test fun holesSpecklesAndStepEdgesDoNotInventAConnectingSurface() {
        val bad = flat(Float.NaN)
        bad[80 + width * 64] = .5f
        assertNull(mesh.build(bad, head, null))
        assertNull(mesh.build(floatArrayOf(1f), head, null))
        val gap = flat(.55f)
        for (y in 55..75) for (x in 78..82) gap[y * width + x] = 0f
        assertNull(raycaster(ray, listOf(mesh.build(gap, head, null)!!)))
        val step = FloatArray(width*height) { if (it % width < width / 2) .55f else .95f }
        val m = mesh.build(step, head, null)!!
        assertNull(raycaster(ray, listOf(m)))
        assertTrue(m.indices.chunked(3).all { face -> face.map { m.vertices[it].z }.distinct().size == 1 })
    }

    @Test fun motionAgeAndResetInvalidateTheDepthWindow() {
        val samples = DepthPoseWindow()
        for (i in 0..12) samples.add(3, PoseSample(head, i * 12L))
        assertNotNull(samples.stable(3, 105, 144))
        assertNull(samples.stable(4, 105, 144))
        assertNull(samples.stable(3, 105, 340))
        samples.add(3, PoseSample(TransformPose(Vec3.UP + Vec3.RIGHT * .05f), 152))
        assertNull(samples.stable(3, 105, 152))
        samples.add(4, PoseSample(head, 167))
        assertNull(samples.stable(4, 162, 167))
    }

    @Test fun freshEyeOnlyNotHeadOrInvalidPoses() {
        val focus = LookAtPointUseCase()
        val input = TrackingFrame(permissions = Permissions(eye = PermissionState.GRANTED),
            active = true, epoch = 1L, head = PoseSample(head, 200), gaze = PoseSample(head, 200))
        val point = head.position + Vec3.FORWARD * .45f
        assertTrue(focus(input, point, 200))
        assertFalse(focus(input, point + Vec3.RIGHT * .22f, 200))
        assertFalse(focus(input, head.position - Vec3.FORWARD, 200))
        assertFalse(focus(input.copy(gaze = null), point, 200))
        assertFalse(focus(input.copy(permissions = Permissions()), point, 200))
        assertFalse(focus(input.copy(gaze = PoseSample(head, 70)), point, 200))
        assertFalse(focus(input.copy(gaze = PoseSample(TransformPose(Vec3.ZERO), 200)), point, 200))
    }
}
