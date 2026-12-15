package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class MeasureAimResolverTest {
    private val resolver = MeasureAimResolver()
    private val pose = PoseSample(TransformPose(Vec3.ZERO), 100)
    private val plane = AnchorMeshSnapshot("desk", SurfaceSource.PLANE,
        TransformPose(Vec3(0f,0f,-2f)),
        listOf(Vec3(-2f,-1f,0f), Vec3(2f,-1f,0f), Vec3.UP), listOf(0,1,2))
    private val room = TrackingFrame(active = true, epoch = 1, head = pose, rightController = pose,
        permissions = Permissions(PermissionState.GRANTED, PermissionState.DENIED),
        anchors = listOf(plane), surfaces = SurfaceAvailability.AVAILABLE)

    private fun aim(frame: TrackingFrame) = resolver.resolve(frame,
        InputEdgeTriggerUseCase().select(frame, InputMethod.RAY, false, 101), MeasurementSession(), null)

    @Test fun stagePlaneMovementInvalidatesCachedTriangle() {
        val start = requireNotNull(aim(room)?.point)
        val moved = plane.copy(pose = TransformPose(Vec3(.3f, 0f, -2.4f)))
        val end = requireNotNull(aim(room.copy(anchors = listOf(moved)))?.point)
        assertEquals(.4f, start.distanceTo(end), .00001f)
        assertNull(aim(room.copy(anchors = emptyList()))?.point)
    }
    @Test fun deniedPermissionCannotReusePreviousHit() {
        assertNotNull(aim(room)?.point)
        val denied = room.copy(permissions = Permissions(PermissionState.DENIED, PermissionState.DENIED))
        assertNull(aim(denied))
    }

    @Test fun headOcclusionRejectsControllerHit() {
        val shield = plane.copy(id = "shield", pose = TransformPose(Vec3(1f,0f,-1f)),
            vertices = listOf(Vec3(-.4f,-1f,0f),Vec3(.4f,-1f,0f),Vec3.UP))
        val otherView = room.copy(head = PoseSample(TransformPose(Vec3(2f,0f,0f)),100))
        assertNotNull(aim(otherView)?.point)
        assertNull(aim(otherView.copy(anchors = listOf(plane, shield)))?.point)
    }
}
