package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class EndpointGrabUseCaseTest {
    private val grab = EndpointGrabUseCase(LineEditingUseCase())
    private val r = PinchHand.RIGHT
    private val l = PinchHand.LEFT
    private fun p(x: Float) = Vec3(x,1f,-.45f)
    private val line = Span(LineInk.MINT,p(.1f),p(.4f),7)
    private fun sample(hand: PinchHand, x: Float, at: Long, down: Boolean, enabled: Boolean = true): Boolean {
        val point = p(x)
        return grab.sample(PinchSample(null,at,7,hand,if (down) .017f else .06f,
            if (hand == r) point else null,point,point),listOf(line),enabled)
    }
    private fun motion(at: Long) = requireNotNull(grab.motion(at) { true })

    @Test fun noTransferOfAnAlreadyClosedHandOrDuplicateOwnership() {
        assertFalse(sample(r,.1f,0,true))
        sample(r,.1f,20,false)
        sample(l,.1f,20,false)
        assertTrue(sample(r,.15f,50,true))
        assertTrue(sample(l,.1f,55,true))
        assertNull(grab.held(l))
        assertEquals(1,grab.count)
        assertTrue(sample(l,.4f,70,true))
        assertEquals(1,grab.count)
        sample(l,.4f,80,false)
        sample(l,.4f,95,true)
        assertEquals(2,grab.count)
    }

    @Test fun losingOneHandDiscardsOnlyItsMotion() {
        sample(l,.1f,0,false); sample(r,.4f,0,false)
        sample(l,.1f,20,true); sample(r,.4f,20,true)
        sample(l,.17f,45,true); sample(r,.5f,45,true)
        sample(r,.49f,160,true)
        sample(r,.49f,230,false)
        val result = motion(240)
        assertTrue(result.finish)
        val updated = result.project(null) { null }
        assertEquals(line.start,updated.start)
        assertEquals(.49f,updated.end.x,.0001f)
    }

    @Test fun firstReleaseKeepsItsOwnProjectionWhileOtherHandKeepsMoving() {
        sample(l,.1f,0,false); sample(r,.4f,0,false)
        sample(l,.1f,20,true); sample(r,.4f,20,true)
        sample(l,.17f,45,true); sample(r,.5f,45,true)
        sample(l,.18f,55,false)
        val m = motion(60)
        val preview = m.project(null) { q ->
            LiveAimSnapshot(7,InputSource.RIGHT_HAND,InputMethod.TOUCH,60,point = q.copy(y=.985f))
        }
        grab.rememberRelease(m,preview)
        sample(r,.6f,90,true); sample(r,.66f,110,false)
        val result = motion(115).project(grab.frozen) { null }
        assertEquals(.985f,result.start.y,.0001f)
        assertEquals(.17f,result.start.x,.0001f)
        assertEquals(1f,result.end.y,.0001f)
        assertEquals(.6f,result.end.x,.0001f)
    }

    @Test fun openingWideAwayFromContactOrCrossingUIWhilePressedCannotHijackAnEndpoint() {
        sample(r,.1f,5,false)
        sample(r,.21f,20,false)
        assertFalse(sample(r,.22f,50,true))
        sample(r,.1f,105,false)
        assertFalse(sample(r,.1f,125,true,enabled=false))
        assertFalse(sample(r,.1f,160,true))
        assertFalse(grab.busy)
    }
}
