package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class PanelPoseUseCaseTest {
    private val panel = PanelPoseUseCase()
    private val head = TransformPose(Vec3.UP)
    @Test fun fixedIsWorldLocked() {
        val start = panel.advance(null, PanelPlacement.FIXED, head, null, null, 10)
        val next = panel.advance(start, PanelPlacement.FIXED, TransformPose(Vec3.RIGHT), null, null, 110)
        assertEquals(1.75f, start.pose.position.distanceTo(head.position), .0001f)
        assertEquals(start.pose.position, next.pose.position)
        assertTrue(start.pose.position.x < 0f && start.pose.position.z < 0f)
    }
    @Test fun nearWristDoesNotGetProjectedOutOfReach() {
        val wrist = TransformPose(Vec3(-.19f,.76f,-.32f))
        val idle = panel.advance(null, PanelPlacement.HAND, head, null, null, 0)
        val lifted = panel.advance(idle, PanelPlacement.HAND, head, wrist, null, 16)
        assertTrue(lifted.pose.position.distanceTo(wrist.position) < .07f)
        assertTrue(lifted.pose.position.distanceTo(head.position) < .5f)
        assertTrue(lifted.pose.position.y > wrist.position.y)
    }
    @Test fun losingLoweredWristRecoversHandleOnceWithoutFollowingHead() {
        val wrist = TransformPose(Vec3(-.2f,.37f,-.14f))
        val down = panel.advance(null,PanelPlacement.HAND,head,wrist,null,10)
        val recovered = panel.advance(down,PanelPlacement.HAND,head,null,null,150)
        assertTrue(recovered.pose.position.z < -.4f)
        assertNull(recovered.lastHandTarget)
        val movedHead = head.copy(position = head.position + Vec3.RIGHT * .12f)
        val pinned = panel.advance(recovered,PanelPlacement.HAND,movedHead,null,null,300)
        assertEquals(recovered.pose.position,pinned.pose.position)
    }
    @Test fun wristLossPinsExactlyAndSupportsSpatialDragAndReturnToFollow() {
        val first = panel.advance(null, PanelPlacement.HAND, head, TransformPose(Vec3.UP), null, 0)
        val held = panel.advance(first, PanelPlacement.HAND, head, null, null, 150)
        val lost = panel.advance(held, PanelPlacement.HAND, head, null, null, 500)
        assertEquals(first.pose.position, held.pose.position)
        assertNull(lost.lastHandTarget)
        assertEquals(first.pose.position, lost.pose.position)
        val moved = panel.drag(lost, Vec3(.25f, .03f, -.2f), head.position)
        assertTrue(moved.pose.position.distanceTo(lost.pose.position) > .1f)
        val stable = panel.advance(moved, PanelPlacement.HAND, head, null, TransformPose(Vec3.RIGHT), 600)
        assertEquals(moved.pose.position, stable.pose.position)
        val wrist = TransformPose(Vec3(-.19f,.76f,-.32f))
        val back = panel.advance(stable, PanelPlacement.HAND, head, wrist, null, 720)
        assertTrue(back.pose.position.distanceTo(wrist.position) < .07f)
        val again = panel.advance(back, PanelPlacement.HAND, head, null, null, 800)
        assertEquals(moved.pose.position, again.pose.position)
    }
}
