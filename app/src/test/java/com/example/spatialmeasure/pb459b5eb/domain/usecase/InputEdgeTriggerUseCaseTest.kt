package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class InputEdgeTriggerUseCaseTest {
    private val input = InputEdgeTriggerUseCase()
    private val pose = PoseSample(TransformPose(Vec3.UP),100)
    private fun pinch(at: Long, strength: Float?, gap: Float? = null, hand: PinchHand = PinchHand.RIGHT,
                      tip: Vec3? = Vec3.UP, epoch: Long = 0, eligible: Boolean = true) =
        input.pinchEdge(PinchSample(strength, at, epoch, hand, gap, tip), eligible)

    @Test fun fingerSeparationReleasesEvenWithFullSdkScore() {
        pinch(0,.1f,.06f)
        assertNotNull(pinch(15,1f,.015f))
        assertNull(pinch(48,1f,.052f))
        assertEquals(InputEdgeTriggerUseCase.Phase.RELEASED,input.phase(PinchHand.RIGHT,48))
        assertEquals(GripPhase.OPEN,PinchSample(1f,48,1,PinchHand.RIGHT,.052f,null).gripPhase())
    }

    @Test fun releaseFilterDoesNotRegrabOnSlowSdkResetOrAOneFrameGlitch() {
        val filter = HandReleaseFilter()
        fun sample(at: Long, gap: Float, strength: Float = 1f) =
            filter.accept(PinchSample(strength,at,1,PinchHand.RIGHT,gap,null))?.gripPhase()
        assertEquals(GripPhase.CLOSED,sample(100,.016f))
        assertNull(sample(116,.035f))
        assertEquals(GripPhase.CLOSED,sample(132,.017f))
        assertNull(sample(150,.036f))
        assertEquals(GripPhase.OPEN,sample(171,.038f))
        assertNull(sample(195,.037f))
        assertEquals(GripPhase.OPEN,sample(209,.059f))
        assertEquals(GripPhase.CLOSED,sample(234,.018f))
    }

    @Test fun heldTriggerAndPinchProduceOnlyOneEvent() {
        val press = ControllerButtons(trigger = true,atMs = 1)
        assertTrue(InputEdgeTriggerUseCase.Edge.ADD in input.buttonEdges(press))
        assertTrue(input.buttonEdges(press.copy(atMs = 2)).isEmpty())
        assertNull(pinch(0, .1f))
        assertNotNull(pinch(10, .9f))
        assertNull(pinch(110, 1f))
        assertNull(pinch(220, 1f))
        assertNull(pinch(225, .1f))
        assertNotNull(pinch(240, .9f))
    }

    @Test fun noPhantomPinchAtStartupAfterDropOrAfterRecenter() {
        assertNull(pinch(0, 1f))
        assertNull(pinch(10, 0f))
        assertNull(pinch(20, null))
        assertNull(pinch(35, 1f))
        assertNull(pinch(50, 0f))
        assertNull(pinch(200, 1f))
        assertNull(pinch(220, 0f))
        assertNull(pinch(230, 1f, epoch = 1))
        assertNull(pinch(250, 0f, epoch = 1))
        assertNotNull(pinch(265, 1f, epoch = 1))
    }

    @Test fun openJointDistanceRearmsWhenSdkReleaseIsAbsent() {
        pinch(0, null, .045f)
        assertNotNull(pinch(10, 1f))
        assertNull(pinch(95, null, .016f))
        assertNull(pinch(190, null, .025f))
        assertNull(pinch(210, 1f))
        assertNull(pinch(215, null, .050f))
        assertNotNull(pinch(230, 1f))
    }

    @Test fun jointOnlyRequiresSustainedContactAndRejectsInvalidFrames() {
        pinch(0, null, .055f)
        assertNull(pinch(8, null, 0f))
        assertNull(pinch(15, Float.NaN, .015f))
        assertNull(pinch(24, null, .017f))
        assertNull(pinch(36, null, .028f))
        assertNull(pinch(50, null, .017f))
        assertNull(pinch(74, null, .016f))
        assertNotNull(pinch(86, null, .016f))
        assertNull(pinch(135, null, .015f))
    }

    @Test fun shutterUsesSameFrameWhileSingleHandCanKeepLastRelaxedPosition() {
        pinch(0, .1f)
        val moved = Vec3.UP + Vec3.RIGHT * .03f
        assertEquals(Vec3.UP, pinch(40, 1f, tip = moved)?.rightTip)
        pinch(230, .1f, hand = PinchHand.LEFT)
        assertEquals(moved, pinch(240, 1f, hand = PinchHand.LEFT, tip = moved)?.rightTip)
        pinch(410, 0f)
        assertEquals(Vec3.RIGHT, pinch(430, 1f, tip = Vec3.RIGHT)?.rightTip)
    }

    @Test fun bothHandsShareCooldownAndPanelPinchMustRelease() {
        pinch(0, 0f)
        pinch(0, 0f, hand = PinchHand.LEFT)
        assertNotNull(pinch(20, 1f))
        assertNull(pinch(25, 1f, hand = PinchHand.LEFT))
        assertNull(pinch(250, 0f))
        assertNull(pinch(270, 1f, eligible = false))
        assertNull(pinch(300, 1f))
        assertNull(pinch(310, 0f))
        assertNotNull(pinch(350, 1f))
    }

    @Test fun lowSdkScoreCannotOverrideSustainedJointContactAndHoldingDoesNotRepeat() {
        fun sample(t: Long,score: Float,gap: Float) =
            input.pinchEdge(PinchSample(score,t,1,PinchHand.RIGHT,gap,Vec3.UP),path=true)
        assertNull(sample(0,.05f,.05f))
        assertNull(sample(15,.2f,.022f))
        assertNotNull(sample(36,.25f,.022f))
        assertNull(sample(68,.08f,.016f))
        assertNull(sample(121,.77f,.015f))
        assertNull(sample(142,.06f,.041f))
        assertNotNull(sample(154,.73f,.024f))
    }

    @Test fun contactNoiseWithoutArmAndSingleShortContactDoNotMark() {
        fun sample(t: Long,gap: Float) =
            input.pinchEdge(PinchSample(.18f,t,1,PinchHand.LEFT,gap,Vec3.UP),path=true)
        assertNull(sample(0,.019f))
        assertNull(sample(26,.019f))
        assertNull(sample(60,.05f))
        assertNull(sample(70,.016f))
        assertNull(sample(80,.017f))
        assertNull(sample(85,.042f))
    }

    @Test fun fingertipAndHandRayWinOverConnectedController() {
        val frame = TrackingFrame(active = true, head = pose, rightController = pose, rightIndexTip = pose,
            rightAim = pose, surfaces = SurfaceAvailability.AVAILABLE,
            permissions = Permissions(PermissionState.GRANTED, PermissionState.GRANTED))
        assertEquals(InputSource.RIGHT_HAND, input.select(frame, InputMethod.TOUCH, false, 105).source)
        assertEquals(InputSource.RIGHT_HAND, input.select(frame, InputMethod.RAY, false, 105).source)
        assertNull(input.select(frame.copy(rightIndexTip = null), InputMethod.TOUCH, false, 105).source)
    }
    @Test fun missingSpaceDoesNotBlockControllerTouchOrInventRay() {
        val frame = TrackingFrame(active = true, head = pose, rightController = pose,
            permissions = Permissions(PermissionState.DENIED, PermissionState.DENIED))
        assertNull(input.select(frame,InputMethod.RAY,false,105).pose)
        assertEquals(pose, input.select(frame,InputMethod.TOUCH,false,105).pose)
        assertNull(input.select(frame,InputMethod.TOUCH,false,221).pose)
    }
}
