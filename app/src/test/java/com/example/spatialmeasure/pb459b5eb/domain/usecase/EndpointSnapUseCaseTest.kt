package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class EndpointSnapUseCaseTest {
    private val snap = EndpointSnapUseCase()
    private val points = listOf(Vec3.ZERO, Vec3.UP, Vec3.RIGHT).mapIndexed { i, p ->
        EndpointSnapUseCase.Endpoint("p$i",p)
    }
    @Test fun hysteresisAndClosing() {
        val near = snap(Vec3.RIGHT * .03f, points, emptyList(), closeArea = true)
        assertTrue(near.duplicate && near.closesArea)
        assertEquals("p0", snap(Vec3.RIGHT * .04f, points, emptyList(), near.key).key)
        assertNull(snap(Vec3.RIGHT * .051f, points, emptyList(), near.key).key)
    }
    @Test fun hiddenAndTouchNeverSnap() {
        val raw = Vec3.UP * .02f
        assertEquals(raw, snap(raw,points,emptyList(),visible = { false }).point)
        assertEquals(raw, snap(raw,points,emptyList(),enableSnap = false).point)
    }
}
