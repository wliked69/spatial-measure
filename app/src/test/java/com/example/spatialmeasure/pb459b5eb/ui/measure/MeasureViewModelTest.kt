package com.example.spatialmeasure.pb459b5eb.ui.measure

import androidx.lifecycle.viewModelScope
import com.example.spatialmeasure.pb459b5eb.data.repository.InMemoryMeasurementSessionRepository
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import com.example.spatialmeasure.pb459b5eb.domain.usecase.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class MeasureViewModelTest {
    private val feed = object : TrackingFeed {
        var watched = emptySet<Long>()
        override fun setFollowTargets(ids: Set<Long>) { watched = ids }
        override val frames = MutableStateFlow(TrackingFrame())
        override val buttons = MutableSharedFlow<ControllerButtons>(extraBufferCapacity = 10)
        override val pinches = MutableSharedFlow<PinchSample>(extraBufferCapacity = 16)
        override fun start() {}
        override fun pause() { frames.value = TrackingFrame() }
        override fun stop() = pause()
        override fun refresh() {}
        override fun close() {}
    }
    private val permissions = object : RuntimePermissions {
        override val results = MutableSharedFlow<PermissionResult>()
        override fun request(permission: MeasurePermission) = false
    }
    private val store = InMemoryMeasurementSessionRepository()
    private var now = 0L
    private lateinit var vm: MeasureViewModel

    @Before fun setUp() {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        vm = MeasureViewModel(store, feed, permissions, { now }, dispatcher)
    }
    @After fun finish() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }
    private fun gaze(x: Float, depth: Float = .45f) = PoseSample(
        TransformPose(Vec3.UP, Quat4.fromTo(Vec3.FORWARD, Vec3(x,0f,-depth))), now)

    private fun move(x: Float, epoch: Long = 1) {
        now += 16
        feed.frames.value = TrackingFrame(permissions = Permissions(PermissionState.DENIED,PermissionState.DENIED, PermissionState.GRANTED),
            gaze = gaze(x, 1f),
            active = true, epoch = epoch, observedAtMs = now, head = PoseSample(TransformPose(Vec3.UP),now),
            rightController = PoseSample(TransformPose(Vec3(x,1f,-1f)),now))
    }
    private fun touch() {
        move(0f)
        vm.onEvent(MeasureEvent.UseTouch)
        vm.onEvent(MeasureEvent.SelectUnit(MeasureUnit.M))
        move(0f)
    }

    @Test fun noGhostPointBeforeTrackingOrOnDeniedRay() {
        assertFalse(vm.state.value.canAdd)
        store.settings { it.copy(method = InputMethod.RAY) }
        move(.1f)
        assertEquals(TrackingStatus.SPACE_BLOCKED, vm.state.value.status)
        vm.onEvent(MeasureEvent.Add)
        assertTrue(store.state.value.draft.points.isEmpty())
    }

    private fun hand(x: Float?, step: Long = 16L, epoch: Long = 1, look: Float? = x) {
        now += step
        feed.frames.value = TrackingFrame(
            permissions = Permissions(PermissionState.DENIED, PermissionState.GRANTED, PermissionState.GRANTED),
            gaze = look?.let { gaze(it) },
            active = true, epoch = epoch, observedAtMs = now, head = PoseSample(TransformPose(Vec3.UP), now),
            rightIndexTip = x?.let { PoseSample(TransformPose(Vec3(it, 1f, -.45f)), now) })
    }

    private fun pinch(value: Float, side: PinchHand = PinchHand.RIGHT) {
        val frame = feed.frames.value
        assertTrue(feed.pinches.tryEmit(PinchSample(value, now, frame.epoch, side, null,
            frame.rightIndexTip?.pose?.position)))
    }

    @Test fun handsOnlyFirstRunSingleStrokeRetainsReadoutAfterLoweringHand() {
        hand(0f)
        assertEquals(InputMethod.TOUCH, vm.state.value.settings.method)
        assertEquals(MeasureUnit.CM, vm.state.value.settings.unit)
        assertEquals(InputSource.RIGHT_HAND, vm.scene.value.aim?.source)
        assertTrue(vm.state.value.canAdd)
        assertFalse(vm.state.value.rayEnabled)
        pinch(0f)
        hand(.02f)
        pinch(1f)
        hand(.07f, 55, look = 0f)
        assertEquals(0f, vm.scene.value.points.single().x, .00001f)
        assertTrue(store.state.value.draft.points.isEmpty())
        pinch(1f)
        hand(.5f, 65)
        assertEquals("50.0 cm", vm.state.value.readout.value)
        pinch(0f)
        hand(.63f, 16, look = null)
        assertEquals(0, vm.state.value.draftCount)
        assertEquals(1, vm.state.value.lines.size)
        assertTrue(vm.state.value.canUndo)
        hand(null)
        assertNull(vm.scene.value.aim)
        assertEquals(.5f, vm.scene.value.lines.single().length, .00001f)
        assertEquals("50.0 cm", vm.state.value.readout.value)
        assertFalse(vm.state.value.canAdd)
        assertEquals(1, store.state.value.lines.size)
        assertEquals(0, vm.state.value.draftCount)
    }

    private fun tap(x: Float) {
        hand(x, 210)
        pinch(0f, PinchHand.LEFT)
        hand(x)
        pinch(1f, PinchHand.LEFT)
        hand(x, 55)
        pinch(0f, PinchHand.LEFT)
        hand(x)
    }

    private fun drag(from: Float, to: Float) {
        hand(from, 210)
        pinch(0f, PinchHand.LEFT)
        hand(from)
        pinch(1f, PinchHand.LEFT)
        hand(from, 55)
        repeat(4) { i ->
            pinch(1f, PinchHand.LEFT)
            hand(from + (to - from) * ((i + 1) / 4f), 45)
        }
        pinch(0f, PinchHand.LEFT)
        hand(to)
    }

    @Test fun repeatedPinchesKeepLinesAndUndoMovesIndividually() {
        drag(.1f,.6f)
        vm.onEvent(MeasureEvent.PickInk(LineInk.LIME))
        drag(.8f,1.05f)
        assertEquals(listOf(LineInk.MINT, LineInk.LIME), vm.state.value.labels.map { it.ink })
        assertEquals(listOf("50.0 cm","25.0 cm"), vm.state.value.labels.map { it.text })
        drag(.1f,.2f)
        assertEquals("40.0 cm", vm.state.value.labels.first().text)
        drag(.6f,.9f)
        assertEquals(listOf("70.0 cm","25.0 cm"), vm.state.value.labels.map { it.text })
        vm.onEvent(MeasureEvent.Undo)
        assertEquals("40.0 cm", vm.state.value.labels.first().text)
        vm.onEvent(MeasureEvent.Undo)
        assertEquals("50.0 cm", vm.state.value.labels.first().text)
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(1, vm.state.value.labels.size)
    }

    @Test fun continuousPullCompletesOnReleaseAndLostDragIsNotAnEdit() {
        drag(.1f,.55f)
        val before = vm.scene.value.lines.single()
        assertEquals("45.0 cm", vm.state.value.labels.single().text)
        hand(.1f, 230)
        pinch(0f)
        hand(.1f)
        pinch(1f)
        hand(.1f, 55)
        hand(.3f)
        assertNotEquals(before, vm.scene.value.lines.single())
        hand(null)
        assertEquals(before, vm.scene.value.lines.single())
    }

    @Test fun capturedFingertipAndMovingHandlesUseSurfaceProjection() {
        val desk = AnchorMeshSnapshot("table", SurfaceSource.PLANE, TransformPose(Vec3(0f,.985f,0f)),
            listOf(Vec3(-1f,0f,0f), Vec3(2f,0f,0f), Vec3(0f,0f,-2f)), listOf(0,1,2))
        fun near(x: Float, dt: Long) {
            now += dt
            feed.frames.value = TrackingFrame(permissions = Permissions(PermissionState.GRANTED,PermissionState.GRANTED, PermissionState.GRANTED),
                gaze = gaze(x),
                active = true, epoch = 1, observedAtMs = now, head = PoseSample(TransformPose(Vec3.UP), now),
                rightIndexTip = PoseSample(TransformPose(Vec3(x, 1f, -.45f)), now),
                anchors = listOf(desk), surfaces = SurfaceAvailability.AVAILABLE)
        }
        near(.1f,210)
        pinch(0f)
        near(.1f,16)
        pinch(1f)
        near(.1f,55)
        pinch(1f)
        near(.55f,35)
        pinch(0f)
        near(.55f,10)
        val measured = vm.scene.value.lines.single()
        assertEquals(.985f, measured.start.y, .0001f)
        assertEquals(.985f, measured.end.y, .0001f)
        near(.1f,220)
        pinch(0f)
        near(.1f,16)
        pinch(1f)
        near(.1f,55)
        near(.25f,16)
        pinch(0f)
        near(.25f,12)
        assertEquals(.985f,vm.scene.value.lines.single().start.y,.0001f)
        assertEquals(.25f,vm.scene.value.lines.single().start.x,.0001f)
        vm.onEvent(MeasureEvent.ToggleSnap)
        near(.4f,16)
        assertEquals(1f,vm.scene.value.aim!!.point!!.y,.0001f)
    }

    @Test fun lookingElsewhereOrAtThePanelCannotPlacePointsEvenWhenTheHeadFacesTheTip() {
        hand(0f, look = .32f)
        assertFalse(vm.state.value.canAdd)
        pinch(0f)
        hand(0f, look = .32f)
        pinch(1f)
        hand(0f, 60)
        assertEquals(0, vm.state.value.draftCount)
        hand(0f, 200)
        pinch(0f)
        hand(0f)
        pinch(1f)
        hand(0f, 25, look = .30f)
        hand(0f, 40)
        assertEquals(0, vm.state.value.draftCount)
        hand(0f, look = null)
        vm.onEvent(MeasureEvent.Add)
        assertEquals(0, vm.state.value.draftCount)
        hand(0f)
        vm.onEvent(MeasureEvent.ControlsHover(true))
        vm.onEvent(MeasureEvent.Add)
        vm.onEvent(MeasureEvent.ControlsHover(false))
        assertEquals(0, vm.state.value.draftCount)
    }

    private fun holdStill(x: Float, lookAway: Boolean = false) {
        hand(x, 240)
        pinch(0f, PinchHand.LEFT)
        hand(x)
        pinch(1f, PinchHand.LEFT)
        hand(x, 56)
        repeat(16) { i ->
            pinch(1f, PinchHand.LEFT)
            hand(x + if (i % 2 == 0) .003f else 0f, 50, look = if (lookAway && i == 7) -.25f else x)
        }
        pinch(0f, PinchHand.LEFT)
        hand(x)
    }

    @Test fun stationaryHoldLocksBothEndsIndependentlyAndRequiresNewGestureToUnlock() {
        drag(.10f,.48f)
        holdStill(.10f)
        assertTrue(store.state.value.lines.single().startLocked)
        holdStill(.48f)
        val locked = store.state.value.lines.single()
        assertTrue(locked.startLocked && locked.endLocked)
        drag(.1f, .2f)
        drag(.48f, .6f)
        assertEquals(locked, store.state.value.lines.single())
        holdStill(.1f)
        val editable = store.state.value.lines.single()
        assertFalse(editable.startLocked)
        assertTrue(editable.endLocked)
        drag(.1f,.2f)
        assertEquals(.2f, store.state.value.lines.single().start.x, .0001f)
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(editable, store.state.value.lines.single())
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(locked, store.state.value.lines.single())
    }

    @Test fun losingEyeContactCancelsLockButReleaseDoesNotNeedASecondLook() {
        drag(.1f,.55f)
        val previous = store.state.value.lines.single()
        holdStill(.1f, lookAway = true)
        assertEquals(previous, store.state.value.lines.single())
        hand(.8f, 220); pinch(0f); hand(.8f); pinch(1f); hand(.8f, 60)
        repeat(5) { pinch(1f); hand(.95f, 40) }
        pinch(0f)
        hand(.95f, look = -.5f)
        assertEquals(previous, store.state.value.lines.first())
        assertEquals(.95f, store.state.value.lines.last().end.x,.0001f)
        assertEquals(0, vm.state.value.draftCount)
    }

    @Test fun editAnExistingPointWithoutLookingButNeverCreateANewOneOrOverrideALock() {
        drag(.1f,.55f)
        fun moveWithoutLooking(start: Float, end: Float) {
            hand(start, 220, look = null)
            pinch(0f, PinchHand.LEFT)
            hand(start, look = -.3f)
            pinch(1f, PinchHand.LEFT)
            hand(start, 55, look = null)
            repeat(5) { i ->
                pinch(1f, PinchHand.LEFT)
                hand(start + (end - start) * (i + 1) / 5f, 42, look = null)
            }
            pinch(0f, PinchHand.LEFT)
            hand(end, look = -.3f)
        }
        moveWithoutLooking(.1f, .27f)
        val line = store.state.value.lines.single()
        assertEquals(.27f, line.start.x, .0001f)
        assertEquals(.55f, line.end.x, .0001f)
        moveWithoutLooking(.6f, .9f)
        assertTrue(store.state.value.draft.points.isEmpty())
        holdStill(.27f)
        assertTrue(store.state.value.lines.single().startLocked)
        moveWithoutLooking(.27f, .42f)
        assertEquals(.27f, store.state.value.lines.single().start.x, .0001f)
    }

    @Test fun rawIconDragNeverLeavesAMeasurementEvenWhenTheUiOnlyReceivesPress() {
        hand(.15f)
        vm.panelGrab.target = PanelGrabUseCase.Target(1, TransformPose(Vec3(.12f,1f,-.45f)), .184f, 314, now)
        fun sampleAt(position: Vec3, closed: Boolean) {
            feed.pinches.tryEmit(PinchSample(null, now, 1, PinchHand.RIGHT,
                if (closed) .015f else .05f,position,position))
        }
        val p = Vec3(.15f,1f,-.45f)
        sampleAt(p,false)
        vm.onEvent(MeasureEvent.GripPress)
        vm.onEvent(MeasureEvent.ControlsHover(true))
        hand(.15f)
        sampleAt(p,true)
        assertTrue(vm.state.value.gripHeld)
        vm.onEvent(MeasureEvent.ControlsHover(false))
        hand(.25f,55,look = null)
        sampleAt(p + Vec3.RIGHT * .1f,true)
        assertTrue(vm.panelGrab.positionForRender()!!.x > .17f)
        hand(.25f)
        sampleAt(p,false)
        assertFalse(vm.state.value.gripHeld)
        assertTrue(store.state.value.draft.points.isEmpty())
        assertTrue(store.state.value.lines.isEmpty())
    }

    private fun grip(side: PinchHand, x: Float, down: Boolean, rightTip: Float? = x) {
        fun point(value: Float) = Vec3(value,1f,-.45f)
        val p = point(x)
        assertTrue(feed.pinches.tryEmit(PinchSample(if (down) 1f else 0f,now,1,side,
            if (down) .017f else .06f, rightTip?.let(::point),p,p)))
    }

    @Test fun rightIndexCanCurlBeyondHitRadiusAndDragByPinchDeltaWithoutLooking() {
        drag(.1f,.55f)
        val original = store.state.value.lines.single()
        val r = PinchHand.RIGHT
        hand(.1f,210,look=null); grip(r,.1f,false)
        hand(.18f,60,look=null); grip(r,.18f,true)
        hand(.18f,22,look=null)
        assertEquals(Handle(original.ink,true),vm.scene.value.handle)
        assertEquals(original,vm.scene.value.lines.single())
        vm.onEvent(MeasureEvent.ControlsHover(true))
        grip(r,.28f,true); hand(.28f,42,look=null)
        assertEquals(.20f,vm.scene.value.lines.single().start.x,.0001f)
        assertEquals(original,store.state.value.lines.single())
        grip(r,.39f,false); hand(.39f,16,look=null)
        assertEquals(.20f,store.state.value.lines.single().start.x,.0001f)
        assertEquals(original.end,store.state.value.lines.single().end)
        assertTrue(store.state.value.draft.points.isEmpty())
    }

    @Test fun eachHandOwnsOneEndAndLastReleaseCommitsOneUndo() {
        drag(.1f,.55f)
        val original = store.state.value.lines.single()
        val l = PinchHand.LEFT
        val r = PinchHand.RIGHT
        hand(.55f,230)
        grip(l,.1f,false,.55f); grip(r,.55f,false)
        hand(.49f,45)
        grip(l,.16f,true,.49f); grip(r,.49f,true)
        hand(.49f,25)
        assertEquals(Handle(original.ink,false),vm.scene.value.handle)
        assertEquals(Handle(original.ink,true),vm.scene.value.secondHandle)
        grip(l,.06f,true,.57f); grip(r,.57f,true)
        hand(.57f,32)
        val preview = vm.scene.value.lines.single()
        assertEquals(0f,preview.start.x,.0001f)
        assertEquals(.63f,preview.end.x,.0001f)
        assertEquals("63.0 cm",vm.state.value.labels.single().text)
        grip(l,.04f,false,.57f)
        hand(.57f,32)
        assertNull(vm.scene.value.secondHandle)
        grip(r,.64f,true); hand(.64f,35)
        assertEquals(original,store.state.value.lines.single())
        grip(r,.72f,false); hand(.72f,16)
        val final = store.state.value.lines.single()
        assertEquals(0f,final.start.x,.0001f)
        assertEquals(.70f,final.end.x,.0001f)
        assertTrue(store.state.value.draft.points.isEmpty())
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(original,store.state.value.lines.single())
    }

    @Test fun leftHandAloneCanEditWithoutRightCursorAndMissingReleaseCancels() {
        drag(.1f,.55f)
        val l = PinchHand.LEFT
        hand(null,220)
        grip(l,.1f,false,null)
        hand(null); grip(l,.14f,true,null)
        hand(null); grip(l,.22f,true,null)
        hand(null); grip(l,.27f,false,null)
        hand(null)
        val final = store.state.value.lines.single()
        assertEquals(.18f,final.start.x,.0001f)
        hand(null,220)
        grip(l,.18f,false,null)
        hand(null); grip(l,.2f,true,null)
        hand(null); grip(l,.3f,true,null)
        hand(null)
        assertNotEquals(final,vm.scene.value.lines.single())
        hand(null,190)
        assertEquals(final,vm.scene.value.lines.single())
        assertEquals(final,store.state.value.lines.single())
    }

    @Test fun sameHandStationaryLockCannotBeBypassedByDraggingAndUnlockNeedsNewPinch() {
        drag(.1f,.55f)
        val r = PinchHand.RIGHT
        fun toggle() {
            hand(.1f,220); grip(r,.1f,false)
            hand(.17f,35,look=.1f); grip(r,.17f,true)
            repeat(16) { hand(.17f,50,look=.1f); grip(r,.17f,true) }
            grip(r,.17f,false); hand(.1f)
        }
        toggle()
        val locked = store.state.value.lines.single()
        assertTrue(locked.startLocked)
        hand(.1f,220); grip(r,.1f,false)
        hand(.16f); grip(r,.16f,true)
        hand(.23f); grip(r,.23f,true)
        hand(.23f); grip(r,.23f,false)
        hand(.23f)
        assertEquals(locked,store.state.value.lines.single())
        toggle()
        assertFalse(store.state.value.lines.single().startLocked)
    }

    @Test fun gazePicksDistantEndpointAndDoesNotSteerOrChangeSelectionAfterPickup() {
        drag(.1f,.55f)
        val original = store.state.value.lines.single()
        val r = PinchHand.RIGHT
        hand(-.3f,240,look=.1f)
        assertEquals(Handle(original.ink,true),vm.scene.value.handle)
        grip(r,-.3f,false)
        hand(-.3f,32,look=.1f); grip(r,-.3f,true)
        hand(-.3f,24,look=.55f)
        assertEquals(original,vm.scene.value.lines.single())
        assertEquals(Handle(original.ink,true),vm.scene.value.handle)
        grip(r,-.21f,true); hand(-.21f,42,look=null)
        grip(r,-.17f,false); hand(-.17f,22,look=null)
        val changed = store.state.value.lines.single()
        assertEquals(.19f,changed.start.x,.0001f)
        assertEquals(original.end,changed.end)
        assertEquals(0,vm.state.value.draftCount)
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(original,store.state.value.lines.single())
    }

    @Test fun physicalContactBeatsOppositeEyeTargetAndNoGazeCannotMakeRemoteDrag() {
        drag(.1f,.55f)
        val r = PinchHand.RIGHT
        hand(.1f,230,look=.55f); grip(r,.1f,false)
        hand(.17f,36,look=.55f); grip(r,.17f,true)
        grip(r,.2f,true); hand(.2f,33,look=.55f)
        grip(r,.3f,false); hand(.3f,20,look=.55f)
        val line = store.state.value.lines.single()
        assertEquals(.13f,line.start.x,.0001f)
        assertEquals(.55f,line.end.x,.0001f)
        hand(-.3f,240,look=null); grip(r,-.3f,false)
        hand(-.3f,20,look=null); grip(r,-.3f,true)
        hand(-.3f,60,look=.55f); grip(r,-.2f,true)
        hand(-.2f); grip(r,-.2f,false); hand(-.2f)
        assertEquals(listOf(line),store.state.value.lines)
        assertEquals(0,vm.state.value.draftCount)
    }

    @Test fun shortStrokeFinishesOnOpenAndTapOrTrackingLossLeavesNoFloatingStart() {
        tap(.1f)
        assertEquals(0,vm.state.value.draftCount)
        assertTrue(vm.scene.value.points.isEmpty())
        assertTrue(store.state.value.lines.isEmpty())
        hand(.2f,230); pinch(0f,PinchHand.LEFT)
        hand(.2f); pinch(1f,PinchHand.LEFT)
        hand(.2f,55); pinch(1f,PinchHand.LEFT)
        hand(.22f,18); pinch(0f,PinchHand.LEFT)
        hand(.32f,15)
        assertEquals(.02f,store.state.value.lines.single().length,.0001f)
        assertEquals(0,vm.state.value.draftCount)
        hand(.64f,230); pinch(0f); hand(.64f); pinch(1f)
        hand(.64f,55); hand(.71f,50)
        hand(null,170)
        assertTrue(vm.scene.value.points.isEmpty())
        assertTrue(store.state.value.draft.points.isEmpty())
        assertEquals(1,store.state.value.lines.size)
    }

    @Test fun openFingersStopDrawingBeforeNextFrameDespiteStaleStrength() {
        val l = PinchHand.LEFT
        fun lag(gap: Float) {
            feed.pinches.tryEmit(PinchSample(1f,now,1,l,gap,feed.frames.value.rightIndexTip!!.pose.position))
        }
        hand(.1f,210); pinch(0f,l)
        hand(.1f); lag(.016f)
        hand(.1f,60); lag(.016f)
        hand(.25f,45); lag(.06f)
        assertEquals(.25f,store.state.value.lines.single().end.x,.0001f)
        assertEquals(0,vm.state.value.draftCount)
        repeat(12) { hand(.48f,30); lag(.042f) }
        assertEquals(0,vm.state.value.draftCount)
        assertEquals(.25f,store.state.value.lines.single().end.x,.0001f)
    }

    @Test fun historyBindingSurvivesMissingFirstFrameAndFollowsTheMeasuredBox() {
        hand(0f)
        val line = Span(LineInk.MINT,Vec3(-.11f,1f,-.59f),Vec3(.11f,1f,-.59f),1)
        assertTrue(store.addLine(line))
        val tracker = DepthObjectTracker()
        fun scene(dx: Int?, step: Long = 85) {
            now += step
            val depth = FloatArray(160*128) { i ->
                if (dx != null && i%160 - dx in 74..85 && i/160 in 60..67) .6f else 2f
            }
            val pose = TransformPose(Vec3.UP)
            feed.frames.value = TrackingFrame(Permissions(PermissionState.GRANTED,PermissionState.GRANTED,
                PermissionState.GRANTED),active=true,epoch=1,observedAtMs=now,head=PoseSample(pose,now),
                gaze=gaze(0f),bodies=tracker.update(depth,pose,now,feed.watched))
        }
        scene(null)
        vm.onEvent(MeasureEvent.OpenHistory)
        vm.onEvent(MeasureEvent.BindLine(line.ink))
        assertEquals(line.ink,vm.state.value.bindingInk)
        scene(null,210); scene(0)
        assertFalse(store.state.value.lines.single().attached)
        scene(0)
        assertNull(vm.state.value.bindingInk)
        assertTrue(line.ink in vm.state.value.following)
        assertTrue(line.ink in vm.state.value.alignedTargets)
        assertEquals(setOf(store.state.value.lines.single().startLink!!.id),feed.watched)
        scene(4)
        assertTrue(vm.state.value.alignedTargets.isEmpty())
        assertTrue(store.state.value.lines.single().start.x > line.start.x + .03f)
        val moved = store.state.value.lines.single()
        scene(null,1200L)
        assertTrue(vm.state.value.following.isEmpty())
        assertTrue(line.ink in vm.state.value.recovering)
        scene(7)
        assertEquals(moved,store.state.value.lines.single())
        scene(8)
        assertTrue(vm.state.value.recovering.isEmpty())
        assertTrue(line.ink in vm.state.value.following)
        assertTrue(store.state.value.lines.single().start.x > moved.start.x + .03f)
        vm.onEvent(MeasureEvent.BindLine(line.ink))
        assertFalse(store.state.value.lines.single().attached)
        scene(8)
        assertTrue(feed.watched.isEmpty())
        vm.onEvent(MeasureEvent.BindLine(line.ink))
        vm.onEvent(MeasureEvent.BindLine(line.ink))
        scene(4,210); scene(4)
        assertFalse(store.state.value.lines.single().attached)
    }

    @Test fun rightHandStrokeUsesClosedPinchMotionNotTheOpeningIndex() {
        val r = PinchHand.RIGHT
        hand(.1f,210); grip(r,.1f,false)
        hand(.14f,25,look=.1f); grip(r,.14f,true)
        hand(.14f,55,look=.1f); grip(r,.14f,true)
        hand(.14f)
        grip(r,.21f,true); hand(.21f,30)
        grip(r,.32f,false); hand(.32f,15)
        val line = store.state.value.lines.single()
        assertEquals(.1f,line.start.x,.0001f)
        assertEquals(.17f,line.end.x,.0001f)
        assertEquals(0,vm.state.value.draftCount)
    }

    @Test fun aPauseAtTheStartLocksItWithoutEndingTheStroke() {
        val l = PinchHand.LEFT
        hand(.1f,210); pinch(0f,l); hand(.1f); pinch(1f,l)
        repeat(16) { hand(.1f,52); pinch(1f,l) }
        assertTrue(vm.scene.value.draftLocked)
        hand(.41f,40); pinch(0f,l); hand(.41f)
        val line = store.state.value.lines.single()
        assertTrue(line.startLocked)
        assertEquals(.41f,line.end.x,.0001f)
        assertTrue(vm.scene.value.points.isEmpty())
    }

    @Test fun hoveringControlsDoesNotFreezeWristAndExpiredWristRestoresGrip() {
        val pose = PanelPoseUseCase()
        hand(.1f)
        vm.onEvent(MeasureEvent.ControlsHover(true))
        fun wrist(x: Float): MeasureSceneFrame {
            now += 40
            feed.frames.value = feed.frames.value.copy(
                head = PoseSample(TransformPose(Vec3.UP),now),
                leftWrist = PoseSample(TransformPose(Vec3(x,.8f,-.43f)),now))
            return vm.scene.value
        }
        val a = wrist(-.2f)
        val first = pose.advance(null,a.placement,a.head,a.leftWrist,null,now)
        val b = wrist(-.13f)
        val second = pose.advance(first,b.placement,b.head,b.leftWrist,null,now)
        assertTrue(second.pose.position.x - first.pose.position.x > .035f)
        assertFalse(vm.state.value.panelPinned)
        assertEquals(0,b.gripBodyHeightDp)
        now += 135L
        feed.frames.value = feed.frames.value.copy(head = PoseSample(TransformPose(Vec3.UP),now))
        assertTrue(vm.state.value.panelPinned)
        assertEquals(314,vm.scene.value.gripBodyHeightDp)
        assertNull(vm.scene.value.leftWrist)
        assertNotNull(wrist(-.2f).leftWrist)
        assertFalse(vm.state.value.panelPinned)
    }

    @Test fun returningLeftHandCannotStealRightHandDrag() {
        hand(.1f)
        val start = Vec3(.1f,1f,-.45f)
        vm.panelGrab.target = PanelGrabUseCase.Target(1,TransformPose(start),.184f,314,now)
        vm.onEvent(MeasureEvent.GripPress)
        val closed = PinchSample(1f,now,1,PinchHand.RIGHT,.012f,start,start)
        feed.pinches.tryEmit(closed)
        assertTrue(vm.state.value.gripHeld)
        now += 33
        feed.frames.value = feed.frames.value.copy(leftWrist = PoseSample(TransformPose(Vec3(-.1f,.8f,-.4f)),now))
        assertTrue(vm.state.value.panelPinned)
        assertNull(vm.scene.value.leftWrist)
        feed.pinches.tryEmit(closed.copy(atMs=now, value=0f, fingerGapM=.06f))
        assertFalse(vm.state.value.gripHeld)
        assertNotNull(vm.scene.value.leftWrist)
        assertTrue(store.state.value.draft.points.isEmpty())
    }

    @Test fun wristLossShowsPanelGripAndFixedModeKeepsItAvailable() {
        hand(.1f)
        assertTrue(vm.state.value.panelPinned)
        feed.frames.value = feed.frames.value.copy(leftWrist = PoseSample(TransformPose(Vec3.UP), now))
        assertFalse(vm.state.value.panelPinned)
        vm.onEvent(MeasureEvent.SelectPlacement(PanelPlacement.FIXED))
        assertTrue(vm.state.value.panelPinned)
    }

    @Test fun panelInputCancelsPendingGestureAndHoldingItDoesNotMark() {
        hand(0f)
        pinch(0f)
        hand(.1f)
        pinch(1f)
        hand(.1f)
        vm.onEvent(MeasureEvent.ControlsHover(true))
        hand(.1f, 55)
        vm.onEvent(MeasureEvent.ControlsHover(false))
        hand(.2f, 90)
        pinch(1f)
        hand(.2f, 55)
        assertTrue(store.state.value.draft.points.isEmpty())
        pinch(0f)
        hand(.2f)
        pinch(1f)
        hand(.2f, 50)
        assertEquals(1, vm.state.value.draftCount)
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(0, vm.state.value.draftCount)
    }

    @Test fun pendingMarkDiscardedOnTrackingLossPauseOrNewEpoch() {
        hand(0f)
        pinch(0f)
        hand(0f)
        pinch(1f)
        hand(null, 60)
        hand(.4f, 200)
        assertEquals(0, vm.state.value.draftCount)
        pinch(0f)
        hand(.4f)
        pinch(1f)
        hand(.4f, 60, epoch = 2)
        assertEquals(0, vm.state.value.draftCount)
        pinch(0f)
        hand(.4f, epoch = 2)
        pinch(1f)
        vm.pauseTracking()
        hand(.4f, 60, epoch = 3)
        assertEquals(0, vm.state.value.draftCount)
    }

    @Test fun touchPreviewAutoRetainsConvertsAndRequiresConfirmedClear() {
        touch()
        vm.onEvent(MeasureEvent.Add)
        move(.5f)
        assertEquals("0.50 m",vm.state.value.readout.value)
        assertFalse(vm.state.value.canSave)
        vm.onEvent(MeasureEvent.Add)
        move(.9f)
        assertTrue(vm.state.value.canUndo)
        assertTrue(vm.state.value.canAdd)
        assertEquals(1, vm.scene.value.lines.size)
        assertEquals("0.50 m",vm.state.value.readout.value)
        vm.onEvent(MeasureEvent.SelectUnit(MeasureUnit.CM))
        vm.onEvent(MeasureEvent.OpenHistory)
        assertEquals("50.0 cm", vm.state.value.lines.single().text)
        vm.onEvent(MeasureEvent.AskClear)
        vm.onEvent(MeasureEvent.DismissClear)
        vm.onEvent(MeasureEvent.ConfirmClear)
        assertEquals(1,vm.state.value.lines.size)
        vm.onEvent(MeasureEvent.AskClear)
        vm.onEvent(MeasureEvent.ConfirmClear)
        assertTrue(vm.state.value.lines.isEmpty())
        assertTrue(vm.state.value.history.isEmpty())
    }

    @Test fun rejectStaleThenRefuseMixedCoordinateFrames() {
        touch()
        now += 150
        vm.onEvent(MeasureEvent.Add)
        assertTrue(store.state.value.draft.points.isEmpty())
        move(0f)
        vm.onEvent(MeasureEvent.Add)
        move(1f,2)
        vm.onEvent(MeasureEvent.Add)
        assertFalse(vm.state.value.canSave)
        assertEquals(1,vm.state.value.draftCount)
        assertTrue(vm.scene.value.points.isEmpty())
        vm.onEvent(MeasureEvent.Undo)
        move(1f,2)
        assertTrue(vm.state.value.canAdd)
    }

    @Test fun triggerUsesNextFreshFrameAndRespectsPanelHover() {
        touch()
        vm.onEvent(MeasureEvent.ControlsHover(true))
        feed.buttons.tryEmit(ControllerButtons(trigger = true,atMs = now,epoch = 1))
        move(.2f)
        assertEquals(0, vm.state.value.draftCount)
        vm.onEvent(MeasureEvent.ControlsHover(false))
        feed.buttons.tryEmit(ControllerButtons(atMs = now,epoch = 1))
        feed.buttons.tryEmit(ControllerButtons(trigger = true,atMs = now,epoch = 1))
        move(.3f)
        assertEquals(1, vm.state.value.draftCount)
        feed.buttons.tryEmit(ControllerButtons(trigger = true,atMs = now,epoch = 1))
        move(.6f)
        assertEquals(1, vm.state.value.draftCount)
    }

    private fun pathAim(point: Vec3, dt: Long, look: Vec3 = point) {
        now += dt
        feed.frames.value = TrackingFrame(
            Permissions(PermissionState.DENIED,PermissionState.GRANTED,PermissionState.GRANTED),
            active = true, epoch = 1, observedAtMs = now, head = PoseSample(TransformPose(Vec3.UP),now),
            gaze = PoseSample(TransformPose(Vec3.UP,Quat4.fromTo(Vec3.FORWARD,look-Vec3.UP)),now),
            rightIndexTip = PoseSample(TransformPose(point),now))
    }

    private fun pathDrag(a: Vec3, b: Vec3, look: Vec3 = b) {
        val l = PinchHand.LEFT
        pathAim(a,220); pinch(0f,l)
        pathAim(a,16); pinch(1f,l)
        pathAim(a,55); pinch(1f,l)
        pathAim(b,36,look); pinch(0f,l)
    }

    private fun pathPoint(x: Float, y: Float = 0f) = Vec3(x,1f+y,-.45f)
    private fun layout() = RulerGeometryUseCase()(vm.scene.value)
    private fun pathEdges() = layout().marks.filter { it.kind == RulerGeometryUseCase.Kind.EDGE }

    @Test fun pathPressAndReleaseCommitIndependentPointsAndOpenCursorDoesNotStretchLastEdge() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        val a = pathPoint(.0f); val b = pathPoint(.10f); val c = pathPoint(.1f,.2f)
        val l = PinchHand.LEFT
        pathAim(a,220); pinch(0f,l)
        pathAim(a,15); pinch(1f,l)
        pathAim(a,55); pinch(1f,l)
        assertEquals(listOf(a),vm.scene.value.points)
        pathAim(b,40)
        assertEquals(1,pathEdges().size)
        pinch(0f,l)
        assertEquals(listOf(a,b),vm.scene.value.points)
        pathAim(c,46)
        assertEquals(1,pathEdges().size)
        pathDrag(b,c)
        assertEquals(listOf(a,b,c),vm.scene.value.points)
        val value = vm.state.value.readout.value
        vm.onEvent(MeasureEvent.Save)
        assertTrue(vm.scene.value.points.isEmpty())
        assertEquals(listOf(a,b,c),vm.scene.value.completedPaths.single().record.points)
        assertEquals(2,pathEdges().size)
        assertEquals(3,vm.state.value.completedPointCount)
        assertEquals(value,vm.state.value.readout.value)
        assertEquals(value,vm.state.value.labels.single().text)
        assertEquals(1,layout().labels.size)
        assertTrue(vm.state.value.canUndo)
        assertFalse(vm.state.value.canSave)
    }

    @Test fun areaStaysClosedAfterFinishAndUndoReopensExactlyOneDraft() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.AREA))
        val a = pathPoint(0f); val b = pathPoint(.2f)
        val c = pathPoint(.2f,.1f); val d = pathPoint(0f,.1f)
        pathDrag(a,b); pathDrag(c,d)
        assertEquals(listOf(a,b,c,d),vm.scene.value.points)
        assertTrue(vm.state.value.canSave)
        vm.onEvent(MeasureEvent.Save)
        pathAim(pathPoint(.3f),230)
        val area = vm.scene.value.completedPaths.single().record.readout as MeasureReadout.Area
        assertEquals(.02f,area.squareMetres,.0001f)
        assertEquals(4,pathEdges().size)
        val previous = vm.state.value.labels.single().text
        vm.onEvent(MeasureEvent.SelectUnit(MeasureUnit.M))
        assertNotEquals(previous,vm.state.value.labels.single().text)
        assertEquals(vm.state.value.readout.value,vm.state.value.labels.single().text)
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(listOf(a,b,c,d),vm.scene.value.points)
        assertTrue(vm.scene.value.completedPaths.isEmpty())
        assertTrue(vm.state.value.history.isEmpty())
        assertEquals(4,pathEdges().size)
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(listOf(a,b,c),vm.scene.value.points)
        assertEquals(3,pathEdges().size)
    }

    @Test fun tapAddsOnePointAndLookingAwayOrLosingTheHandCannotAddReleaseVertex() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        val a = pathPoint(-.14f); val b = pathPoint(.1f)
        pathDrag(a,pathPoint(-.137f))
        assertEquals(listOf(a),vm.scene.value.points)
        pathDrag(b,pathPoint(.24f),a)
        assertEquals(listOf(a,b),vm.scene.value.points)
        val c = pathPoint(.21f)
        pathAim(c,250); pinch(0f)
        pathAim(c,16); pinch(1f)
        pathAim(c,56); pinch(1f)
        hand(null,170)
        hand(.28f); pinch(0f)
        assertEquals(listOf(a,b,c),vm.scene.value.points)
    }

    @Test fun rightHandPathUsesClosedPinchCentreInsteadOfTheOpeningFinger() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        val r = PinchHand.RIGHT
        hand(.10f,230); grip(r,.10f,false)
        hand(.1f,16); grip(r,.08f,true,.1f)
        hand(.10f,55); grip(r,.08f,true,.1f)
        grip(r,.2f,true,.21f); hand(.22f,36)
        grip(r,.3f,false,.3f)
        val points = vm.scene.value.points
        assertEquals(2,points.size)
        assertEquals(.1f,points.first().x,.001f)
        assertEquals(.22f,points.last().x,.001f)
    }

    @Test fun separateContoursDoNotBridgeOrShareLabelsAndNeverCrossModesOrEpochs() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        pathDrag(pathPoint(0f),pathPoint(.1f)); vm.onEvent(MeasureEvent.Save)
        val first = vm.state.value.labels.single()
        pathDrag(pathPoint(.15f),pathPoint(.22f))
        assertEquals(2,pathEdges().size)
        assertTrue(first in vm.state.value.labels)
        vm.onEvent(MeasureEvent.Save)
        assertEquals(2,pathEdges().size)
        assertEquals(2,layout().labels.map { it.ink }.toSet().size)
        assertEquals(2,vm.state.value.history.size)
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.AREA))
        assertTrue(pathEdges().isEmpty())
        assertFalse(vm.state.value.canUndo)
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        assertEquals(2,pathEdges().size)
        hand(.1f,32,epoch=2)
        assertTrue(pathEdges().isEmpty())
        assertTrue(vm.state.value.labels.isEmpty())
        assertEquals(2,vm.state.value.history.size)
        assertFalse(vm.state.value.canUndo)
    }

    @Test fun overflowKeepsEightDistinctReadoutsWithoutDiscardingSavedResultsAndClearRemovesAll() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        repeat(9) { n ->
            pathDrag(pathPoint(0f,n*.02f),pathPoint(.1f,n*.02f))
            assertEquals(minOf(8,n+1),layout().labels.map { it.ink }.toSet().size)
            vm.onEvent(MeasureEvent.Save)
        }
        assertEquals(8,pathEdges().size)
        assertEquals(8,vm.state.value.labels.map { it.ink }.toSet().size)
        assertEquals(9,vm.state.value.history.size)
        vm.onEvent(MeasureEvent.OpenHistory)
        vm.onEvent(MeasureEvent.AskClear)
        vm.onEvent(MeasureEvent.ConfirmClear)
        assertTrue(pathEdges().isEmpty())
        assertTrue(vm.state.value.labels.isEmpty())
        assertTrue(vm.state.value.history.isEmpty())
    }

    private fun pathGrip(p: Vec3, down: Boolean, at: Vec3 = p) {
        assertTrue(feed.pinches.tryEmit(PinchSample(if (down) .76f else .05f, now,1,PinchHand.RIGHT,
            if (down) .018f else .054f,at,p,at)))
    }

    private fun moveVertex(from: Vec3, to: Vec3) {
        pathAim(from,210); pathGrip(from,false)
        pathAim(from,24); pathGrip(from,true)
        pathAim(to,46); pathGrip(to,true)
        pathAim(to,35); pathGrip(to+Vec3.UP*.05f,false)
    }

    @Test fun canDragEachDraftCornerWithoutAddingPointsAndUndoOneOperationAtATime() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        val a = pathPoint(-.12f); val b = pathPoint(.04f); val c = pathPoint(.17f,.1f)
        pathDrag(a,b); pathDrag(c,c)
        val original = listOf(a,b,c)
        for ((index,position) in original.withIndex()) {
            val end = position+Vec3.UP*.06f
            moveVertex(position,end)
            assertEquals(original.toMutableList().apply { this[index]=end },store.state.value.draft.points)
            assertEquals(2,pathEdges().size)
            vm.onEvent(MeasureEvent.Undo)
            assertEquals(original,vm.scene.value.points)
        }
    }

    @Test fun savedPolylineCornerMovesBothSegmentsUpdatesReadoutAndKeepsOtherPathAndDraft() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        val a = pathPoint(-.2f); val b = pathPoint(0f); val c = pathPoint(.2f)
        pathDrag(a,b); pathDrag(c,c)
        vm.onEvent(MeasureEvent.Save)
        pathDrag(pathPoint(-.1f,.15f),pathPoint(.1f,.15f))
        vm.onEvent(MeasureEvent.Save)
        val all = store.state.value.history
        val d = pathPoint(.3f)
        pathDrag(d,d)
        val newB = pathPoint(.02f,-.1f)
        pathAim(b,220); pathGrip(b,false)
        pathAim(b,22); pathGrip(b,true)
        assertEquals(PathVertex(all.last().id,1),vm.scene.value.highlightedVertex)
        pathAim(newB,36); pathGrip(newB,true)
        assertEquals(all,store.state.value.history)
        assertEquals(newB,vm.scene.value.completedPaths.last().record.points[1])
        assertEquals(3,pathEdges().size)
        pathGrip(pathPoint(.25f),false)
        val edited = store.state.value.history
        assertEquals(all.first(),edited.first())
        assertEquals(all.last().id,edited.last().id)
        assertEquals(listOf(a,newB,c),edited.last().points)
        assertNotEquals(all.last().readout,edited.last().readout)
        assertEquals(listOf(d),store.state.value.draft.points)
        assertEquals(vm.state.value.history.last().value,vm.state.value.labels.last().text)
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(all,store.state.value.history)
        assertEquals(listOf(d),store.state.value.draft.points)
        vm.onEvent(MeasureEvent.Undo)
        assertTrue(store.state.value.draft.points.isEmpty())
    }

    @Test fun gazeCanGrabASavedCornerAtADistanceAndLookingAwayDoesNotSteerTheDrag() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        val a = pathPoint(-.12f); val b = pathPoint(.12f)
        pathDrag(a,b); vm.onEvent(MeasureEvent.Save)
        val finger = pathPoint(.3f); val offset = Vec3.UP*.08f
        pathAim(finger,240,a); pathGrip(finger,false)
        pathAim(finger,32,a); pathGrip(finger,true)
        pathAim(finger+offset,40,b); pathGrip(finger+offset,true)
        pathGrip(finger+offset,false)
        val record = store.state.value.history.single()
        assertEquals(a+offset,record.points.first())
        assertEquals(b,record.points.last())
        assertEquals(0,vm.state.value.draftCount)
    }

    @Test fun lostPathGrabAndReleaseOnAnotherVertexDoNotCorruptHistory() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        val a = pathPoint(-.08f); val b = pathPoint(.08f)
        pathDrag(a,b); vm.onEvent(MeasureEvent.Save)
        val saved = store.state.value.history.single()
        moveVertex(a,b)
        assertEquals(saved,store.state.value.history.single())
        pathAim(a,220); pathGrip(a,false)
        pathAim(a,22); pathGrip(a,true)
        pathAim(pathPoint(-.14f),30); pathGrip(pathPoint(-.14f),true)
        hand(null,210)
        assertEquals(saved,store.state.value.history.single())
        assertEquals(saved,vm.scene.value.completedPaths.single().record)
        assertNull(vm.scene.value.highlightedVertex)
    }

    @Test fun closedAreaMovesACornerWithinItsPlaneAndRecalculatesArea() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.AREA))
        val a = pathPoint(-.1f); val b = pathPoint(.1f)
        val c = pathPoint(.1f,.12f); val d = pathPoint(-.1f,.12f)
        pathDrag(a,b); pathDrag(c,d); vm.onEvent(MeasureEvent.Save)
        moveVertex(c,c+Vec3.UP*.06f+Vec3.FORWARD*.03f)
        val changed = store.state.value.history.single()
        assertEquals(c.z,changed.points[2].z,.001f)
        assertEquals(.030f,(changed.readout as MeasureReadout.Area).squareMetres,.0001f)
        assertEquals(4,pathEdges().size)
        vm.onEvent(MeasureEvent.Undo)
        assertEquals(listOf(a,b,c,d),store.state.value.history.single().points)
    }

    @Test fun lighterPathPinchUsesGazeAtPressNotAGazeRecheckAfterTheDelay() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        val a = pathPoint(-.1f); val b = pathPoint(.15f)
        pathAim(a,220); pinch(.1f,PinchHand.LEFT)
        pathAim(a,20); pinch(.73f,PinchHand.LEFT)
        pathAim(a,55,b)
        assertEquals(listOf(a),store.state.value.draft.points)
        pinch(.1f,PinchHand.LEFT)
        pathAim(b,55,a); pinch(.76f,PinchHand.LEFT)
        pathAim(b,55,b)
        assertEquals(listOf(a),store.state.value.draft.points)
    }

    @Test fun fourthPointWithDepthErrorProjectsBackAndClosesWithoutLosingTheFirstThree() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.AREA))
        val a = pathPoint(-.12f); val b = pathPoint(.12f)
        val c = pathPoint(.12f,.16f); val d = pathPoint(-.12f,.16f)
        pathDrag(a,b); pathDrag(c,c)
        assertEquals(3,pathEdges().size)
        val drifted = d+Vec3.FORWARD*.078f
        pathDrag(drifted,drifted)
        assertEquals(4,vm.state.value.draftCount)
        assertTrue(vm.scene.value.closeConfirmed)
        assertEquals(listOf(a,b,c),vm.scene.value.points.take(3))
        assertEquals(d.z,vm.scene.value.points.last().z,.0001f)
        assertEquals(4,pathEdges().size)
        assertEquals((a+d)*.5f,pathEdges().last().pose.position)
        assertTrue(vm.state.value.canSave)
        vm.onEvent(MeasureEvent.Save)
        assertEquals(4,pathEdges().size)
        val area = store.state.value.history.single().readout as MeasureReadout.Area
        assertEquals(.0384f,area.squareMetres,.0001f)
    }

    @Test fun outOfPlaneFourthPointCannotHideClosureOrProduceFalseArea() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.AREA))
        val a = pathPoint(-.12f); val b = pathPoint(.12f)
        val c = pathPoint(.12f,.16f); val d = pathPoint(-.12f,.16f)+Vec3.FORWARD*.22f
        pathDrag(a,b); pathDrag(c,d)
        assertEquals(4,pathEdges().size)
        assertTrue(vm.scene.value.closeConfirmed)
        assertFalse(vm.state.value.canSave)
        assertTrue(vm.state.value.contextGuide.contains("平面"))
        assertEquals("—",vm.state.value.readout.value)
        vm.onEvent(MeasureEvent.Save)
        assertTrue(vm.state.value.history.isEmpty())
        vm.onEvent(MeasureEvent.Undo)
        assertTrue(vm.state.value.canSave)
        assertEquals(3,pathEdges().size)
    }

    @Test fun invalidTemporaryPointCannotOpenTheLastGoodTriangle() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.AREA))
        val a = pathPoint(-.1f); val b = pathPoint(.1f); val c = pathPoint(.1f,.13f)
        pathDrag(a,b)
        val l = PinchHand.LEFT
        pathAim(c,230); pinch(0f,l); pathAim(c,20); pinch(1f,l)
        pathAim(c,56); pinch(1f,l)
        val last = vm.state.value.readout.value
        assertEquals(3,pathEdges().size)
        pathAim(pathPoint(-.1f,.13f) + Vec3.FORWARD*.24f,35)
        assertEquals(last,vm.state.value.readout.value)
        assertEquals(3,pathEdges().size)
        assertEquals((a+c)*.5f,pathEdges().last().pose.position)
    }

    @Test fun crossedAreaShowsClosedOutlineAndReportsWhyItCannotBeSaved() {
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.AREA))
        pathDrag(pathPoint(-.1f),pathPoint(.1f,.15f))
        pathDrag(pathPoint(.1f),pathPoint(-.1f,.15f))
        assertEquals(4,pathEdges().size)
        assertFalse(vm.state.value.canSave)
        assertTrue(vm.state.value.contextGuide.contains("交叉"))
    }

    @Test fun draftsIndependentAndNoAddDuringPause() {
        touch()
        vm.onEvent(MeasureEvent.Add)
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.POLYLINE))
        assertEquals(0,vm.state.value.draftCount)
        vm.onEvent(MeasureEvent.SelectMode(MeasureMode.DISTANCE))
        assertEquals(1,vm.state.value.draftCount)
        vm.pauseTracking()
        assertFalse(vm.state.value.canAdd)
        assertNull(vm.scene.value.head)
    }
}
