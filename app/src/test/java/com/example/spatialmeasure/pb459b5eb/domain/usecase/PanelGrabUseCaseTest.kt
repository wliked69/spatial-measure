package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class PanelGrabUseCaseTest {
    private val grip = PanelGrabUseCase()
    private val head = TransformPose(Vec3.UP)
    private val panel = TransformPose(Vec3(0f, 1f, -.56f))
    private val start = Vec3(.2f,.7f,-.39f)
    private fun target(at: Long) = PanelGrabUseCase.Target(7,panel,.184f,314,at)
    private fun frame(at: Long, eye: Vec3? = target(at).icon) = TrackingFrame(
        permissions = Permissions(hand=PermissionState.GRANTED,eye=PermissionState.GRANTED),
        active = true, epoch = 7, head = PoseSample(head,at),
        gaze = eye?.let { PoseSample(TransformPose(head.position,Quat4.fromTo(Vec3.FORWARD,it-head.position)),at) })
    private fun sample(at: Long, p: Vec3, down: Boolean, hand: PinchHand = PinchHand.RIGHT) =
        PinchSample(null,at,7,hand,if (down) .015f else .05f,p,p)
    private fun open(at: Long, eye: Vec3? = target(at).icon) {
        val f = frame(at,eye)
        grip.update(f,at,true)
        grip.target = target(at)
        grip.update(f,at,true)
        assertFalse(grip.sample(sample(at,start,false),f,at,true))
    }

    @Test fun eyeSelectsIconThenHandMovesInAllThreeAxesWithoutComposeEventsOrMoreGaze() {
        open(100)
        assertTrue(grip.hot(100))
        assertTrue(grip.sample(sample(120,start,true),frame(120),120,true))
        assertTrue(grip.held)
        assertEquals(panel.position,grip.positionForRender())
        val delta = Vec3(.074f,.035f,-.056f)
        assertTrue(grip.sample(sample(180,start+delta,true),frame(180,null),180,true))
        val pinned = requireNotNull(grip.positionForRender())
        assertTrue(pinned.x > .06f && pinned.y > 1.02f && pinned.z < -.60f)
        assertTrue(grip.sample(sample(190,start,false,PinchHand.LEFT),frame(190,null),190,true))
        assertTrue(grip.held)
        assertTrue(grip.sample(sample(210,start,false),frame(210,null),210,true))
        assertFalse(grip.held)
        assertEquals(pinned,grip.positionForRender())
        assertNull(grip.positionForRender())
        assertTrue(grip.ignoreNative(220))
    }

    @Test fun lookingAtButtonsOrHoldingBeforeEnteringDoesNotMovePanel() {
        open(100,panel.position - Vec3.UP * .025f)
        assertFalse(grip.hot(100))
        assertFalse(grip.sample(sample(112,start,true),frame(112,panel.position),112,true))
        grip.target = target(310)
        grip.update(frame(310),310,true)
        assertFalse(grip.sample(sample(310,start,true),frame(310),310,true))
        assertNull(grip.positionForRender())
    }

    @Test fun pointerPressCanSelectIconWhenEyeIsUnavailableAndTrackingLossReleases() {
        open(100,null)
        grip.pointer(110)
        assertTrue(grip.sample(sample(125,start,true),frame(125,null),125,true))
        grip.update(frame(310,null),310,true)
        assertFalse(grip.held)
        grip.update(frame(316).copy(epoch=9),316,true)
        assertNull(grip.target)
        assertNull(grip.positionForRender())
    }

    @Test fun systemPressCanCaptureFirstPinchButGazeAloneCannotClaimAnAlreadyClosedHand() {
        val f = frame(100)
        grip.update(f,100,true)
        grip.target = target(100)
        grip.update(f,100,true)
        assertFalse(grip.sample(sample(100,start,true),f,100,true))
        grip.pointer(109)
        assertTrue(grip.sample(sample(112,start,true),frame(112,null),112,true))
        assertTrue(grip.held)
    }

    @Test fun readyPinchSurvivesWideJointEstimateAndUsesPinchPoseWhenJointsDrop() {
        open(100)
        val closing = sample(110,start,true).copy(value = .95f, fingerGapM = .041f)
        assertTrue(grip.sample(closing,frame(110),110,true))
        val moved = closing.copy(atMs = 150, fingerGapM = null, rightTip = null,
            pinchCenter = start + Vec3.RIGHT * .08f)
        assertTrue(grip.sample(moved,frame(150,null),150,true))
        assertTrue(grip.positionForRender()!!.x > .05f)
        assertTrue(grip.sample(moved.copy(value = 0f,atMs = 172),frame(172),172,true))
        assertFalse(grip.held)
    }

    @Test fun onlyHandleRespondsToHandRayWithoutGaze() {
        val t = target(100)
        fun aim(point: Vec3) = frame(100,null).copy(rightAim = PoseSample(
            TransformPose(start, Quat4.fromTo(Vec3.FORWARD,point-start)),100))
        assertTrue(t.hit(aim(t.icon),100))
        assertFalse(t.hit(aim(panel.position),100))
        assertFalse(t.hit(aim(t.icon),300))
    }
}
