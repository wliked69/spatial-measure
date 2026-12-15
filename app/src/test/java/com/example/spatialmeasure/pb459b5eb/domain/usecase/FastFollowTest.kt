package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class FastFollowTest {
    private val head = TransformPose(Vec3.UP)
    private val z = .60f
    private val pixel = 2f*z*DepthLens.tanX/DepthLens.width
    private val tracker = DepthObjectTracker()
    private fun depth(vararg offsets: Int) = FloatArray(160*128) { i ->
        if (i/160 in 60..67 && offsets.any { i%160-it in 74..85 }) z else 2f
    }
    private fun position(x: Int) = Vec3(x*pixel,1f,-z)
    private val initial = tracker.update(depth(-30),head,100).bodies.values.single()
    private val id = initial.id
    private val ids = setOf(id)
    private fun frame(at: Long, vararg x: Int, tip: Vec3? = null) =
        tracker.update(depth(*x),head,at,ids,finger=tip)
    private fun assertAt(x: Int, frame: BodyFrame) {
        assertEquals(position(x).x,frame.bodies.getValue(id).center.x,.002f)
    }

    @Test fun speedBurstAndAbruptStopUseMeasuredCentres() {
        // 15.7 cm per 80 ms, then a stop and reversal. Never coast after stopping.
        assertAt(-15,frame(180,-15))
        assertAt(0,frame(260,0))
        assertAt(15,frame(340,15))
        assertAt(15,frame(420,15))
        assertAt(7,frame(500,7))
    }

    @Test fun missingFrameDuringFastTranslationReacquiresBeyondOldDistanceLimit() {
        assertAt(-24,frame(140,-24))
        assertAt(-18,frame(180,-18))
        assertFalse(id in frame(225).bodies)
        assertAt(4,frame(330,4))
    }

    @Test fun predictionSelectsMovingTargetInsteadOfSimilarObjectLeftBehind() {
        assertAt(-16,frame(180,-16))
        assertAt(-2,frame(260,-2))
        assertAt(12,frame(340,-2,12))
    }

    @Test fun motionAloneCannotCreateAnObservationOrCrossToADistantBox() {
        assertAt(-19,frame(170,-19))
        assertAt(-8,frame(240,-8))
        assertFalse(id in frame(310).bodies)
        assertFalse(id in frame(380,45).bodies)
        assertFalse(id in frame(750,45).bodies)
    }

    @Test fun verifiedHandMotionFindsAcceleratingBoxButWavingOverBlankDepthDoesNotMoveLine() {
        assertAt(-30,frame(150,-30,tip=position(-26)))
        assertAt(-26,frame(200,-26,tip=position(-22)))
        assertFalse(id in frame(240,tip=position(-14)).bodies)
        assertAt(-3,frame(330,-3,tip=position(1)))
        assertFalse(id in frame(380,tip=position(7)).bodies)
    }

    @Test fun handThatNeverMovedWithBoxCannotSteerTheSearchToAnUnrelatedObject() {
        assertAt(-30,frame(150,-30,tip=position(-26)))
        assertAt(-30,frame(205,-30,tip=position(-26)))
        assertFalse(id in frame(330,-5,tip=position(-1)).bodies)
    }

    @Test fun movingReacquisitionDoesNotRequireBoxToStopForTwoFrames() {
        assertFalse(id in frame(550,-23).bodies)
        assertAt(-16,frame(625,-16))
    }

    @Test fun burstModeEndsAfterLossAndStopsImmediatelyOnDetach() {
        val cadence = FollowCadence()
        assertEquals(75L,cadence.period(0,emptySet(),emptySet()))
        assertEquals(33L,cadence.period(90,ids,ids))
        assertEquals(33L,cadence.period(1200,ids,emptySet()))
        assertEquals(75L,cadence.period(1650,ids,emptySet()))
        assertEquals(33L,cadence.period(1750,ids,ids))
        assertEquals(75L,cadence.period(1800,emptySet(),ids))
    }
}
