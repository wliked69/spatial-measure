package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.data.repository.InMemoryMeasurementSessionRepository
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class BoxBindingTest {
    private val camera = TransformPose(Vec3.UP)
    private val sensor = DepthObjectTracker()
    private val repo = InMemoryMeasurementSessionRepository()
    private val z = .60f
    private val w = DepthLens.width
    private val pitch = z * 2 * DepthLens.tanX / w
    private val line = Span(LineInk.MINT,Vec3(-.31f,1f,-z),Vec3(.31f,1f,-z),1)
    private fun box(x: Int, distance: Float = z) = FloatArray(w*DepthLens.height) { i ->
        if (i%w in x..x+5 && i/w in 62..65) distance else 2f
    }

    @Test fun smallBoxConnectedToDeskByNarrowDepthBridgeIsStillTracked() {
        fun desk(dx: Int) = FloatArray(w*DepthLens.height) { i ->
            val x = i%w - dx
            val y = i/w
            when {
                x in 74..85 && y in 60..67 -> z
                x == 80 && y in 68..85 -> z
                y >= 86 -> z
                else -> 1.8f
            }
        }
        val initial = sensor.update(desk(0),camera,100)
        val id = initial.contact(Vec3(0f,1f,-z))!!.id
        assertEquals(1,initial.bodies.size)
        val moved = sensor.update(desk(4),camera,180)
        assertEquals(id,moved.contact(Vec3(4*pitch,1f,-z))!!.id)
        assertEquals(4*pitch,moved.bodies.getValue(id).center.x,.002f)
    }

    @Test fun manualBindingFindsABoxBetweenOldSamplesAndPreservesLength() {
        val initial = sensor.update(box(62),camera,100)
        val raised = line.copy(start=line.start.copy(z=-.55f),end=line.end.copy(z=-.55f))
        assertTrue(repo.addLine(raised))
        for (p in listOf(raised.start,raised.end,raised.start.lerp(raised.end,.5f))) assertNull(initial.contact(p))
        assertTrue(repo.toggleBinding(raised.ink,initial,1))
        val attached = repo.state.value.lines.single()
        assertTrue(attached.attached)
        assertEquals(attached.startLink!!.id,attached.endLink!!.id)
        assertEquals(-z,attached.start.z,.001f)
        assertEquals(raised.length,attached.length,.0001f)
        repo.follow(sensor.update(box(66),camera,180),1)
        assertEquals(attached.start.x + 4*pitch,repo.state.value.lines.single().start.x,.001f)
        repo.undo()
        assertEquals(raised,repo.state.value.lines.single())
    }

    @Test fun manualBindingRejectsDistantSurfacesAndCompetingTargets() {
        val far = sensor.update(box(77,1.3f),camera,100)
        assertNull(far.match(line,camera))
        val both = FloatArray(160*128) { i ->
            if ((i%160 in 60..69 || i%160 in 90..99) && i/160 in 60..67) z else 2f
        }
        val scene = sensor.update(both,camera,180)
        assertEquals(2,scene.bodies.size)
        assertNull(scene.match(line))
        val right = camera.copy(rotation=Quat4.fromTo(Vec3.FORWARD,Vec3(.15f,0f,-z)))
        assertTrue(scene.match(line,right)!!.body.center.x > 0f)
    }

    @Test fun delayedSearchRequiresDistinctConsistentDepthFramesAndExpires() {
        val search = BindingSearch(line,50)
        assertFalse(search.accepts(sensor.update(box(76),camera,100)))
        val missing = sensor.update(FloatArray(160*128),camera,260)
        assertFalse(search.confirm(missing,null))
        val a = sensor.update(box(76),camera,350)
        assertFalse(search.confirm(a,a.match(line)))
        assertFalse(search.confirm(a,a.match(line)))
        val b = sensor.update(box(76),camera,430)
        assertTrue(search.confirm(b,b.match(line)))
        assertTrue(search.expired(6051))
        assertFalse(search.accepts(sensor.update(box(76),camera,6100)))
    }
}
