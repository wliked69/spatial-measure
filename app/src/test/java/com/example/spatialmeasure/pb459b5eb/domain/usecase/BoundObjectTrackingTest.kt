package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.data.repository.InMemoryMeasurementSessionRepository
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class BoundObjectTrackingTest {
    private val camera = TransformPose(Vec3.UP)
    private val sensor = DepthObjectTracker()
    private val repo = InMemoryMeasurementSessionRepository()
    private val z = .60f
    private val pitch = z * 2 * DepthLens.tanX / DepthLens.width
    private val line = Span(LineInk.MINT, Vec3(-.11f,1f,-.59f),Vec3(.11f,1f,-.59f),1)
    private fun scene(vararg boxes: Int, desk: Boolean = false, distance: Float = z) =
        FloatArray(160*128) { i ->
            val x = i%160
            val y = i/160
            if (desk && y >= 68 || y in 60..67 && boxes.any { x-it in 74..85 }) distance else 1.8f
        }
    private fun bind(): Span {
        val frame = sensor.update(scene(0),camera,100)
        assertTrue(repo.addLine(line))
        assertTrue(repo.toggleBinding(line.ink,frame,1,frame.match(line,camera)))
        return repo.state.value.lines.single()
    }

    @Test fun initialBindingIgnoresMenuGazeAndNearbyHandAndClosesEvenSmallAirGap() {
        val frame = sensor.update(scene(0),camera,100)
        val away = camera.copy(rotation=Quat4.fromTo(Vec3.FORWARD, Vec3(.35f,0f,-z)))
        assertNull(frame.match(line,away))
        assertNull(frame.match(line,camera,listOf(Vec3(0f,1f,-z))))
        val target = frame.match(line,camera)!!
        assertTrue(repo.addLine(line))
        assertTrue(repo.toggleBinding(line.ink,frame,1,target))
        val result = repo.state.value.lines.single()
        assertEquals(-z,result.start.z,.0001f)
        assertEquals(-z,result.end.z,.0001f)
        assertEquals(line.length,result.length,.0001f)
    }

    @Test fun lookingAtBoxOverridesCloserDecoyUnderAnotherPortionOfLine() {
        val farEnd = line.copy(start=line.start.copy(x=-.28f),end=line.end.copy(x=.28f))
        val image = scene(0)
        for (i in image.indices) if (i%160 in 95..105 && i/160 in 60..67) image[i]=.59f
        val f = sensor.update(image,camera,100)
        assertEquals(2,f.bodies.size)
        assertNull(f.match(farEnd))
        assertEquals(0f,f.match(farEnd,camera)!!.body.center.x,.001f)
    }

    @Test fun shallowFaceSmallerThanErodedMinimumCanBeBoundAndMoved() {
        fun lowBox(dx: Int) = FloatArray(160*128) { i ->
            if (i%160-dx in 77..82 && i/160 in 62..65) z else z+.018f
        }
        val initial = sensor.update(lowBox(0),camera,100)
        val match = initial.match(line,camera)!!
        assertTrue(repo.addLine(line))
        assertTrue(repo.toggleBinding(line.ink,initial,1,match))
        repo.follow(sensor.update(lowBox(3),camera,180,setOf(match.body.id)),1)
        assertEquals(line.start.x + 3*pitch,repo.state.value.lines.single().start.x,.002f)
    }

    @Test fun firstFrameAlreadyJoinedToTheTableCanBeTargetedWithoutEverLiftingTheBox() {
        val first = sensor.update(scene(0,desk=true),camera,100)
        val match = first.match(line,camera)!!
        assertEquals(1,first.bodies.size)
        assertTrue(repo.addLine(line))
        assertTrue(repo.toggleBinding(line.ink,first,1,match))
        repo.follow(sensor.update(scene(5,desk=true),camera,180,setOf(match.body.id)),1)
        assertEquals(line.start.x + 5*pitch,repo.state.value.lines.single().start.x,.002f)
    }

    @Test fun visibleDepthFootprintNeedsActualEdgesAndCompensatesHeadMotion() {
        val source = sensor.update(scene(0),camera,100).bodies.values.single()
        val finder = DepthFootprint()
        val shifted = camera.copy(position=Vec3.UP + Vec3.RIGHT*(4*pitch))
        assertNull(finder.find(source,FloatArray(160*128) { z },camera,80))
        assertNull(finder.find(source,scene(),camera,80))
        val face = finder.find(source,scene(-4,desk=true),shifted,80)!!
        assertEquals(source.center.x,face.center.x,pitch*1.1f)
        assertEquals(source.id,face.id)
    }

    @Test fun followsActualFaceWhenBottomEdgeAndTableBecomeOneComponent() {
        val base = bind()
        val id = base.startLink!!.id
        val merged = scene(4,desk=true)
        val frame = sensor.update(merged,camera,180,setOf(id))
        assertTrue(frame.bodies.containsKey(id))
        repo.follow(frame,1)
        val moved = repo.state.value.lines.single()
        assertEquals(base.start.x + 4*pitch,moved.start.x,pitch*1.1f)
        assertEquals(base.length,moved.length,.0001f)
        repo.follow(sensor.update(scene(7),camera,260,setOf(id)),1)
        assertEquals(base.start.x + 7*pitch,repo.state.value.lines.single().start.x,.002f)
    }

    @Test fun twoFreshFramesRecoverOldIdentityAfterLongerThanAnonymousTrackLifetime() {
        val base = bind()
        val id = base.startLink!!.id
        val targets = setOf(id)
        repo.follow(sensor.update(scene(),camera,180,targets),1)
        val first = sensor.update(scene(7),camera,1650,targets)
        assertFalse(id in first.bodies)
        repo.follow(first,1)
        assertEquals(base,repo.state.value.lines.single())
        val second = sensor.update(scene(8),camera,1730,targets)
        assertTrue(id in second.bodies)
        repo.follow(second,1)
        assertEquals(base.start.x + 8*pitch,repo.state.value.lines.single().start.x,.002f)
        repo.undo()
        assertEquals(line,repo.state.value.lines.single())
    }

    @Test fun blankDepthUniformWallAndFarJumpCannotDriveTheLine() {
        val base = bind()
        val id = base.startLink!!.id
        for ((n,image) in listOf(FloatArray(160*128),FloatArray(160*128) { z },
            scene(38),scene(38)).withIndex()) {
            val frame = sensor.update(image,camera,180L+80L*n,setOf(id))
            assertFalse(id in frame.bodies)
            repo.follow(frame,1)
            assertEquals(base,repo.state.value.lines.single())
        }
    }

    @Test fun reacquisitionRefusesTwoEquallyPlausibleBoxes() {
        val base = bind()
        val id = base.startLink!!.id
        for (time in listOf(1250L,1330L)) {
            val frame = sensor.update(scene(-9,9),camera,time,setOf(id))
            assertFalse(id in frame.bodies)
        }
    }

    @Test fun previouslyVisibleNeighbourIsNotStolenWhenTargetDisappears() {
        fun pair(both: Boolean) = FloatArray(160*128) { i ->
            if (i/160 in 61..66 && (both && i%160 in 77..82 || i%160 in 86..91)) z else 2f
        }
        val first = sensor.update(pair(true),camera,100)
        val id = first.match(line,camera)!!.body.id
        val neighbour = first.bodies.keys.single { it != id }
        for (time in listOf(180L,260L,1250L,1330L)) {
            val frame = sensor.update(pair(false),camera,time,setOf(id))
            assertFalse(id in frame.bodies)
            if (time < 1000) assertTrue(neighbour in frame.bodies)
        }
    }

    @Test fun headsetTranslatedButBoxDidNotMoveAndOldTargetsExpire() {
        val base = bind()
        val id = base.startLink!!.id
        val head = TransformPose(Vec3.UP + Vec3.RIGHT*(4*pitch))
        repo.follow(sensor.update(scene(-4),head,180,setOf(id)),1)
        assertEquals(base.start.x,repo.state.value.lines.single().start.x,.0001f)
        for (t in listOf(5600L,5680L)) {
            assertFalse(id in sensor.update(scene(0),camera,t,setOf(id)).bodies)
        }
    }
}
