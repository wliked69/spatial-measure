package com.example.spatialmeasure.pb459b5eb.ui.measure

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import com.example.spatialmeasure.pb459b5eb.domain.usecase.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MeasureViewModel(
    private val sessions: SessionStore,
    private val tracking: TrackingFeed,
    private val permissions: RuntimePermissions,
    private val clock: () -> Long,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val calculator: MeasurementCalculatorUseCase = MeasurementCalculatorUseCase(),
    private val report: (String) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(MeasureUiState())
    val state: StateFlow<MeasureUiState> = _state.asStateFlow()
    private val _scene = MutableStateFlow(MeasureSceneFrame())
    val scene: StateFlow<MeasureSceneFrame> = _scene.asStateFlow()
    private val edges = InputEdgeTriggerUseCase()
    private val releases = PinchHand.entries.associateWith { HandReleaseFilter() }
    private val aimResolver = MeasureAimResolver()
    private val presenter = MeasureReadoutPresenter(calculator)
    private val editing = LineEditingUseCase()
    private val endpoints = EndpointGrabUseCase(editing)
    private val vertices = PathVertexGrabUseCase()
    private var endpointPreview: Span? = null
    private val looking = LookAtPointUseCase()
    internal val panelGrab = PanelGrabUseCase()
    private var trackingEpoch: Long? = null
    private var lastBodyFrame = Long.MIN_VALUE
    private var binding: BindingSearch? = null
    private val boundBaseline = mutableMapOf<LineInk, Span>()
    private val lastSeen = mutableMapOf<Long, Long>()
    private val missing = mutableSetOf<Long>()
    private data class Hold(
        val hand: PinchHand, val at: Long, val epoch: Long, val method: InputMethod,
        val start: Vec3, val handle: Handle?, val original: Span?, val first: LiveAimSnapshot,
        val pinchOrigin: Vec3? = null, val mode: MeasureMode = MeasureMode.DISTANCE,
        var mayLock: Boolean = mode == MeasureMode.DISTANCE,
    ) {
        val editing = original != null && handle != null
        val locked = original != null && handle != null && original.locked(handle.first)
        var last = first
        var startLocked = false
        var closedCenter = pinchOrigin
        var moved = false
    }
    private var hold: Hold? = null
    private var page = MeasurePage.MEASURE
    private var showingClear = false
    private var hover = false
    private var leftControlsAt: Long? = null
    private var preferGaze = false
    private var revision = 0L
    private var aim: LiveAimSnapshot? = null
    private var suppressedSample: Pair<Long, Long>? = null
    private var permissionPending: MeasurePermission? = null
    private var permissionTime: Long? = null
    private var notice = ""
    private var noticeAt = 0L
    private var historyInput: List<SavedMeasurement>? = null
    private var historyUnit: MeasureUnit? = null
    private var historyEpoch: Long? = null
    private var historyMode: MeasureMode? = null
    private var formattedHistory = emptyList<HistoryRow>()
    private var completedPaths = emptyList<CompletedPath>()
    private var completedLabels = emptyList<DimensionLabel>()
    private var pathInk = LineInk.MINT
    private var lastAreaStatus = ""
    private data class PendingMark(val source: InputSource, val epoch: Long, val atMs: Long,
        val dedicatedButton: Boolean = false, val captured: LiveAimSnapshot? = null, val hand: PinchHand? = null,
        val editHandle: Handle? = null, val center: Vec3? = null)
    private var mark: PendingMark? = null

    init {
        viewModelScope.launch { tracking.frames.collect(::onFrame) }
        viewModelScope.launch { tracking.buttons.collect(::onButtons) }
        viewModelScope.launch { tracking.pinches.collect(::onPinch) }
        viewModelScope.launch { permissions.results.collect(::onPermissionResult) }
    }

    fun startTracking() = tracking.start()

    internal fun allowNativePanelDrag() = !endpoints.busy && !vertices.busy && !panelGrab.ignoreNative(clock())

    fun pauseTracking() {
        panelGrab.reset()
        tracking.pause()
        invalidateAim()
        hover = false
        render()
    }

    fun stopTracking() {
        panelGrab.reset()
        tracking.stop()
        invalidateAim()
        hover = false
        render()
    }

    override fun onCleared() {
        tracking.close()
        super.onCleared()
    }

    fun onEvent(event: MeasureEvent) {
        // An in-flight physical edit owns the pinch even when a hand crosses the wrist panel.
        if ((endpoints.busy || vertices.busy) && event !is MeasureEvent.ControlsHover) return
        if (event == MeasureEvent.Undo && hold?.let { !it.editing && it.mode == MeasureMode.DISTANCE } == true) {
            invalidateAim()
            render()
            return
        }
        val current = _state.value
        if (mark?.source == InputSource.RIGHT_HAND && event !is MeasureEvent.ControlsHover) mark = null
        if (event !is MeasureEvent.ControlsHover) hold = null
        when (event) {
            MeasureEvent.GripPress -> {
                panelGrab.pointer(clock())
                mark = null
                return
            }
            MeasureEvent.Options -> if (page == MeasurePage.MEASURE) open(MeasurePage.OPTIONS)
            is MeasureEvent.PickInk -> if (page == MeasurePage.MEASURE &&
                sessions.state.value.lines.none { it.ink == event.ink }) {
                sessions.settings { it.copy(nextInk = event.ink) }
            }
            is MeasureEvent.BindLine -> if (page == MeasurePage.HISTORY && !showingClear) bind(event.ink)
            is MeasureEvent.DeleteLine -> if (page == MeasurePage.HISTORY && !showingClear) {
                sessions.removeLine(event.ink)
                invalidateAim()
                announce("已移除，可撤回")
            }
            MeasureEvent.ToggleSnap -> if (permissionPending == null && page == MeasurePage.MEASURE) {
                if (tracking.frames.value.permissions.space != PermissionState.GRANTED) {
                    sessions.settings { it.copy(surfaceSnap = true) }
                    requestPermission(MeasurePermission.LIVE_DEPTH)
                } else {
                    sessions.settings { it.copy(surfaceSnap = !it.surfaceSnap) }
                    invalidateAim()
                }
            }
            is MeasureEvent.ControlsHover -> {
                if (hover && !event.inside) leftControlsAt = clock()
                hover = event.inside
                if (hover) mark = null
                return
            }
            is MeasureEvent.SelectMode -> if (canUseWorkflow() && current.settings.mode != event.value) {
                sessions.settings { it.copy(mode = event.value) }
                invalidateAim()
            }
            is MeasureEvent.SelectMethod -> if (canUseWorkflow() &&
                (event.value == InputMethod.RAY && current.rayEnabled ||
                    event.value == InputMethod.TOUCH && current.touchEnabled)
            ) {
                preferGaze = false
                sessions.settings { it.copy(method = event.value) }
                invalidateAim()
            }
            is MeasureEvent.SelectUnit -> if (canUseWorkflow()) sessions.settings { it.copy(unit = event.value) }
            is MeasureEvent.SelectPlacement -> if (canUseWorkflow()) sessions.settings { it.copy(placement = event.value) }
            MeasureEvent.Add -> tryAdd()
            MeasureEvent.Undo -> if (page == MeasurePage.MEASURE && current.canUndo) {
                suppressPose()
                sessions.undo(tracking.frames.value.epoch)
                invalidateAim()
            }
            MeasureEvent.Save -> save()
            MeasureEvent.OpenHistory -> if (!showingClear) open(MeasurePage.HISTORY)
            MeasureEvent.OpenPermissions -> if (!showingClear) open(MeasurePage.PERMISSIONS)
            MeasureEvent.BackToMeasure -> if (!showingClear && permissionPending == null) open(MeasurePage.MEASURE)
            MeasureEvent.AskClear -> if (page == MeasurePage.HISTORY && sessions.state.value.hasContent) showingClear = true
            MeasureEvent.ConfirmClear -> if (page == MeasurePage.HISTORY && showingClear) {
                showingClear = false
                sessions.clear()
                suppressPose()
                invalidateAim()
                announce("本次会话已清空")
            }
            MeasureEvent.DismissClear -> showingClear = false
            is MeasureEvent.RequestPermission -> requestPermission(event.value)
            MeasureEvent.UseTouch -> if (page == MeasurePage.MEASURE && current.canUseTouch) {
                sessions.settings { it.copy(method = InputMethod.TOUCH) }
                preferGaze = false
                invalidateAim()
            }
            MeasureEvent.UseGaze -> if (page == MeasurePage.MEASURE && current.canUseGaze) {
                sessions.settings { it.copy(method = InputMethod.RAY) }
                preferGaze = true
                invalidateAim()
            }
            MeasureEvent.RetryTracking -> if (permissionPending == null && page != MeasurePage.HISTORY) {
                open(MeasurePage.MEASURE)
                tracking.refresh()
            }
        }
        render()
    }

    private fun open(next: MeasurePage) {
        page = next
        showingClear = false
        invalidateAim()
    }

    private fun invalidateAim() {
        binding = null
        endpoints.reset()
        vertices.reset()
        endpointPreview = null
        aim = null
        mark = null
        hold = null
        revision++
    }

    private fun suppressPose() {
        val frame = tracking.frames.value
        suppressedSample = frame.epoch to (selected(frame, clock()).pose?.atMs ?: clock())
    }

    private fun requestPermission(permission: MeasurePermission) {
        if (permissionPending != null || page != MeasurePage.PERMISSIONS && page != MeasurePage.MEASURE) return
        val frame = tracking.frames.value
        val current = when (permission) {
            MeasurePermission.LIVE_DEPTH -> frame.permissions.space
            MeasurePermission.HAND_TRACKING -> frame.permissions.hand
            MeasurePermission.EYE_TRACKING -> frame.permissions.eye
        }
        if (current == PermissionState.GRANTED) {
            announce("该权限已允许")
            return
        }
        permissionPending = permission
        permissionTime = clock()
        if (!permissions.request(permission)) {
            permissionPending = null
            permissionTime = null
            announce("暂时无法打开系统授权；请回到应用后重试。")
        }
    }

    private fun onPermissionResult(result: PermissionResult) {
        if (permissionPending != result.permission) return
        permissionPending = null
        permissionTime = null
        if (result.state != PermissionState.UNKNOWN) {
            announce(when {
                result.state == PermissionState.GRANTED -> "权限已允许，正在重新检查追踪。"
                result.permission == MeasurePermission.LIVE_DEPTH -> "实时深度未授权，仍可直触"
                result.permission == MeasurePermission.EYE_TRACKING -> "未授权眼动，不会创建测点"
                else -> "未允许手部追踪。可在「追踪与权限」中重新申请。"
            })
            open(MeasurePage.MEASURE)
            // A new sensor session invalidates every pending eye/hand decision.
            tracking.refresh()
        }
        render()
    }

    // The icon and the rendered attachment must agree about ownership. While dragging,
    // a reacquired left hand must not move the target out from under the pinch.
    private fun panelWrist(frame: TrackingFrame, now: Long): TransformPose? {
        if (!frame.active || panelGrab.held || sessions.state.value.settings.placement != PanelPlacement.HAND ||
            frame.permissions.hand != PermissionState.GRANTED || frame.head?.fresh(now) != true) return null
        return frame.leftWrist?.takeIf { it.fresh(now) }?.pose
    }

    private fun isPinned(frame: TrackingFrame, now: Long) = panelWrist(frame, now) == null

    private fun freshBodies(frame: TrackingFrame, now: Long) =
        frame.bodies?.takeIf { frame.active && frame.permissions.space == PermissionState.GRANTED &&
            now - it.at in 0..DepthMeshUseCase.MAX_AGE_MS && (sessions.state.value.settings.surfaceSnap ||
            sessions.state.value.settings.method == InputMethod.RAY) }

    private fun bind(ink: LineInk) {
        val frame = tracking.frames.value
        val line = sessions.state.value.lines.find { it.ink == ink && it.epoch == frame.epoch } ?: return
        val cancel = binding?.line?.ink == ink
        binding = null
        when {
            cancel -> announce("已取消贴物")
            line.attached -> if (sessions.toggleBinding(ink,null,frame.epoch)) {
                boundBaseline.remove(ink)
                announce("已停止跟随")
            }
            line.startLocked && line.endLocked -> announce("两端都已锁定，请先解锁")
            frame.permissions.space != PermissionState.GRANTED -> announce("请先在主页允许实时吸附")
            !sessions.state.value.settings.surfaceSnap && sessions.state.value.settings.method != InputMethod.RAY ->
                announce("请先在主页打开实时吸附")
            else -> {
                binding = BindingSearch(line,clock())
                report("Object binding requested")
            }
        }
    }

    private suspend fun searchBinding(frame: TrackingFrame, bodies: BodyFrame?, now: Long) {
        val search = binding ?: return
        val line = search.line
        if (!frame.active || frame.epoch != line.epoch || frame.permissions.space != PermissionState.GRANTED ||
            line !in sessions.state.value.lines || page != MeasurePage.HISTORY || showingClear) {
            binding = null
            return
        }
        if (search.expired(now)) {
            binding = null
            report("Object binding timeout; frames=${search.frames} objects=${search.seenObjects} hits=${search.hits}")
            announce(when {
                search.frames == 0 -> "没有稳定深度 · 请停稳头部再试"
                !search.seenObjects -> "没找到独立轮廓 · 请让盒子与背景分开"
                search.hits == 0 -> "未对准 · 让线靠近盒面，移开手并看着盒子"
                else -> "轮廓不稳定 · 请换个角度再试"
            })
            return
        }
        if (bodies == null || !search.accepts(bodies)) return
        val gaze = frame.gaze?.takeIf { it.fresh(now) && frame.permissions.eye == PermissionState.GRANTED }?.pose
        val hands = listOfNotNull(frame.rightIndexTip,frame.leftWrist)
            .filter { it.fresh(now) }.map { it.pose.position }
        // Never treat a brief loss of eye samples while looking away from the
        // menu as an instruction to grab an arbitrary neighbouring component.
        val match = if (frame.permissions.eye == PermissionState.GRANTED && gaze == null) null
            else withContext(compute) { bodies.match(line,gaze,hands) }
        val live = tracking.frames.value
        if (binding !== search || !live.active || live.epoch != line.epoch || live.permissions != frame.permissions ||
            clock() - bodies.at !in 0..DepthMeshUseCase.MAX_AGE_MS || search.expired(clock()) ||
            !search.confirm(bodies,match) || match == null) return
        binding = null
        if (sessions.toggleBinding(line.ink,bodies,line.epoch,match)) {
            boundBaseline[line.ink] = sessions.state.value.lines.first { it.ink == line.ink }
            report("Object binding aligned; frames=${search.frames} hits=${search.hits} gaze=${gaze != null}")
            announce("已对准 · 缓慢移动盒子验证跟随")
        } else announce("贴物未完成，请重试")
    }

    private fun maintainTargets(frame: TrackingFrame, bodies: BodyFrame?, now: Long, session: MeasurementSession) {
        val enabled = frame.active && frame.permissions.space == PermissionState.GRANTED &&
            (session.settings.surfaceSnap || session.settings.method == InputMethod.RAY)
        val ids = buildSet {
            if (!enabled) return@buildSet
            for (line in session.lines) if (line.epoch == frame.epoch) {
                if (!line.startLocked) line.startLink?.id?.takeIf { it > 0 }?.let(::add)
                if (!line.endLocked) line.endLink?.id?.takeIf { it > 0 }?.let(::add)
            }
            binding?.candidateId?.let(::add)
        }
        tracking.setFollowTargets(ids)
        lastSeen.keys.retainAll(ids)
        missing.retainAll(ids)
        for (id in ids) {
            if (bodies != null && id in bodies.bodies) {
                lastSeen[id] = bodies.at
                if (missing.remove(id)) report("Object tracking reacquired")
            } else if (now - (lastSeen[id] ?: now) > 350L && missing.add(id)) {
                report("Object tracking paused; depth=${bodies != null} objects=${bodies?.bodies?.size ?: 0}")
            }
        }
        boundBaseline.entries.removeAll { (ink, base) ->
            val current = session.lines.find { it.ink == ink && it.epoch == base.epoch }
            when {
                current == null || current.startLink != base.startLink || current.endLink != base.endLink -> true
                current.start.distanceTo(base.start) > .018f || current.end.distanceTo(base.end) > .018f -> {
                    report("Bound line moved with object")
                    true
                }
                else -> false
            }
        }
    }

    private suspend fun onFrame(frame: TrackingFrame) {
        val now = clock()
        panelGrab.update(frame, now, !showingClear && isPinned(frame, now))
        if (frame.active && frame.epoch != trackingEpoch) {
            if (trackingEpoch != null) sessions.archivePreviousEpoch(frame.epoch)
            trackingEpoch = frame.epoch
            lastSeen.clear()
            missing.clear()
            boundBaseline.clear()
            lastBodyFrame = Long.MIN_VALUE
            invalidateAim()
        }
        if (permissionTime?.let { now - it >= 30_000L } == true) {
            permissionPending = null
            permissionTime = null
        }
        if (endpoints.busy && (!frame.active || frame.head?.fresh(now) != true ||
                frame.permissions.hand != PermissionState.GRANTED || frame.handProviderDenied ||
                endpoints.original !in sessions.state.value.lines)) invalidateAim()
        if (!vertices.valid(frame,now,sessions.state.value.settings.mode)) invalidateAim()
        val motion = endpoints.motion(now) { looking(frame,it,now) }
        val frozenEnd = endpoints.frozen
        val selection = selected(frame, now)
        val bodies = freshBodies(frame, now)
        searchBinding(frame,bodies,now)
        if (bodies != null && bodies.at != lastBodyFrame) {
            lastBodyFrame = bodies.at
            val grab = hold
            val skip = binding?.line?.ink ?: motion?.original?.ink ?: grab?.handle?.ink ?: mark?.editHandle?.ink ?:
                sessions.state.value.availableInk.takeIf { grab != null || mark != null }
            sessions.follow(bodies, frame.epoch, skip)
        }
        val snapshot = sessions.state.value
        maintainTargets(frame,bodies,now,snapshot)
        val working = page == MeasurePage.MEASURE && !showingClear
        tracking.setDepthEnabled(snapshot.settings.surfaceSnap || snapshot.settings.method == InputMethod.RAY)
        val localRevision = revision
        val previous = aim?.takeIf { it.epoch == frame.epoch && it.source == selection.source }?.snapKey
        val press = mark?.takeIf { it.captured != null && now - it.atMs >= PANEL_GRACE_MS }
        var pressedAim = press?.captured
        var adjusted: Span? = null
        val drawing = hold?.takeIf { !it.editing && it.pinchOrigin != null && it.method == selection.method }
        val drawSelection = if (drawing != null && selection.source == InputSource.RIGHT_HAND) {
            val p = drawing.start + (requireNotNull(drawing.closedCenter) - requireNotNull(drawing.pinchOrigin))
            selection.copy(pose = PoseSample(TransformPose(p), now))
        } else selection
        val resolved = withContext(compute) {
            // Project the translated endpoints, not the fingers bent around the pinch.
            // Resolve both against one depth frame, off the UI thread.
            if (motion != null) {
                adjusted = motion.project(frozenEnd) { point ->
                    if (!snapshot.settings.surfaceSnap || frame.surfaces != SurfaceAvailability.AVAILABLE)
                        null
                    else aimResolver.resolve(frame, selection.copy(method = InputMethod.TOUCH,
                        source = InputSource.RIGHT_HAND, pose = PoseSample(TransformPose(point),now)), snapshot,null)
                }
            }
            // Apply the same real-surface projection to the captured finger as to the preview.
            val frozen = press?.captured
            if (frozen?.method == InputMethod.TOUCH && frozen.point != null && working) {
                val pose = PoseSample(TransformPose(frozen.point), frozen.sampledAtMs)
                pressedAim = aimResolver.resolve(frame, selection.copy(pose = pose), snapshot, previous)
            }
            aimResolver.resolve(frame, if (working) drawSelection else selection.copy(pose = null), snapshot, previous)
        }
        val current = tracking.frames.value
        val currentSelection = selected(current, clock())
        if (motion != null && localRevision == revision && endpoints.original === motion.original &&
            current.epoch == frame.epoch && current.active && current.permissions == frame.permissions &&
            current.head?.fresh(clock()) == true) {
            val replacement = requireNotNull(adjusted)
            when {
                motion.lock != null && endpoints.count == 1 -> {
                    val first = motion.lock.first
                    val changed = sessions.toggleLock(motion.original, first)
                    invalidateAim()
                    if (changed) announce(if (motion.original.locked(first)) "已解锁，重新捏住可移动"
                        else "位置已锁定 · 静止长按可解锁")
                }
                motion.finish -> {
                    val changed = replacement != motion.original && sessions.moveLine(motion.original,replacement)
                    report("Endpoint release; committed=$changed movedEnds=${motion.moves.size}")
                    invalidateAim()
                    if (changed) announce(if (motion.moves.size == 2) "两个端点已移动" else "端点已移动")
                }
                else -> {
                    endpoints.rememberRelease(motion,replacement)
                    endpointPreview = replacement
                }
            }
        }
        if (localRevision == revision && current.epoch == frame.epoch &&
            current.permissions == frame.permissions && currentSelection.source == selection.source &&
            currentSelection.method == selection.method
        ) aim = resolved
        if (hold != null) updateHold(current, currentSelection, clock())
        val pending = mark
        if (pending != null) {
            if (!canConfirmSensor(pending) || snapshot.settings.mode == MeasureMode.DISTANCE &&
                pending.editHandle == null && pending.captured != null &&
                !looking(current, pending.captured.point, clock())) mark = null
            else if (pending.captured != null) {
                // Panel presses may arrive a few frames after the SDK pinch. Wait for
                // them, but never substitute a newer finger position for the captured one.
                if (press === pending && localRevision == revision && current.permissions == frame.permissions) {
                    mark = null
                    val captured = pressedAim
                    if (captured != null && captured.source == InputSource.RIGHT_HAND &&
                        currentSelection.method == captured.method && captured.method == pending.captured.method &&
                        clock() - captured.sampledAtMs in 0..PoseSample.MAX_POSE_AGE_MS
                    ) startGesture(captured, pending)
                }
            } else if (validAim(current, currentSelection, clock())?.let { it.sampledAtMs >= pending.atMs - SENSOR_ALIGNMENT_MS } == true) {
                mark = null
                tryAdd()
            }
        }
        render()
    }

    private fun selected(frame: TrackingFrame, now: Long) =
        edges.select(frame, sessions.state.value.settings.method, preferGaze, now)

    private fun canUseWorkflow() = !showingClear && (page == MeasurePage.MEASURE || page == MeasurePage.OPTIONS)

    private fun onButtons(sample: ControllerButtons) {
        if (sample.epoch != tracking.frames.value.epoch) return
        val signal = edges.buttonEdges(sample)
        val candidate = PendingMark(InputSource.RIGHT_CONTROLLER, sample.epoch, sample.atMs,
            dedicatedButton = sample.a || sample.x)
        if (!canConfirmSensor(candidate)) return
        if (InputEdgeTriggerUseCase.Edge.UNDO in signal) onEvent(MeasureEvent.Undo)
        else if (InputEdgeTriggerUseCase.Edge.ADD in signal) mark = candidate
    }

    private fun onPinch(raw: PinchSample) {
        val frame = tracking.frames.value
        if (!frame.active || raw.epoch != frame.epoch) return
        val time = clock()
        if (time - raw.atMs !in 0..PoseSample.MAX_POSE_AGE_MS) return
        val sample = releases.getValue(raw.hand).accept(raw) ?: return
        if (vertices.busy) {
            // A grabbed vertex owns both pinch edges. Neither may create a new point.
            edges.pinchEdge(sample,false,path=true)
            val session = sessions.state.value
            if (!vertices.valid(frame,time,session.settings.mode)) {
                invalidateAim()
            } else {
                val change = vertices.sample(sample,edges.phase(sample.hand,time),session)
                if (!vertices.busy) {
                    val moved = change != null && sessions.moveVertex(change)
                    report("Vertex released; mode=${session.settings.mode} moved=$moved")
                    invalidateAim()
                    if (moved) announce("已移动测点 · 可撤回")
                }
            }
            render()
            return
        }
        val action = hold
        if (action?.hand == sample.hand && action.pinchOrigin != null && sample.gripPhase() == GripPhase.CLOSED) {
            sample.pinchCenter?.takeIf { it.isFinite() }?.let { action.closedCenter = it }
        }
        if (!endpoints.busy && panelGrab.sample(sample, frame, time, !showingClear && permissionPending == null &&
                hold == null && isPinned(frame, time))) {
            // Keep the input latches in sync. No click-through, even on the release frame.
            edges.pinchEdge(sample, false)
            mark = null
            hold = null
            leftControlsAt = time
            render()
            return
        }
        val session = sessions.state.value
        val mayEdit = page == MeasurePage.MEASURE && !showingClear && permissionPending == null &&
            hold == null && !panelGrab.hot(time) && frame.active && frame.head?.fresh(time) == true &&
            frame.permissions.hand == PermissionState.GRANTED && !frame.handProviderDenied &&
            session.settings.mode == MeasureMode.DISTANCE &&
            session.draft.points.isEmpty() && session.lines.isNotEmpty()
        val focus = if (mayEdit && !hover) editing.gaze(session.lines,frame,time) else null
        val before = endpoints.count
        if (endpoints.sample(sample,session.lines,mayEdit,focus,frame.head?.pose?.position)) {
            edges.pinchEdge(sample,false)
            mark = null
            if (endpoints.count > before) {
                notice = ""
                report("Endpoint captured; hand=${sample.hand} hands=${endpoints.count} remote=${endpoints.remote(sample.hand)}")
            }
            return
        }
        if (endpoints.busy) return
        val candidate = PendingMark(InputSource.RIGHT_HAND, sample.epoch, sample.atMs)
        val path = session.settings.mode != MeasureMode.DISTANCE
        val available = hold == null && mark == null && !panelGrab.hot(time) &&
            leftControlsAt?.let { sample.atMs - it < PANEL_GRACE_MS } != true
        val eligible = available && canConfirmSensor(candidate)
        val canEditPath = path && available && page == MeasurePage.MEASURE && !showingClear &&
            permissionPending == null && !hover && frame.head?.fresh(time) == true &&
            frame.permissions.hand == PermissionState.GRANTED && !frame.handProviderDenied
        val edge = edges.pinchEdge(sample, eligible || canEditPath,path)
        if (action?.hand == sample.hand &&
            edges.phase(sample.hand,time) == InputEdgeTriggerUseCase.Phase.RELEASED) {
            // Commit the last closed sample now, before a later frame can erase the
            // release or move the cursor to the already opened index.
            if (sample !== raw) report("Stroke release by finger separation")
            updateHold(frame,selected(frame,time),time)
            render()
            return
        }
        if (edge == null) return
        val now = clock()
        val selection = selected(frame, now)
        if (canEditPath) {
            val allowGaze = sample.hand == PinchHand.RIGHT &&
                (selection.method == InputMethod.RAY || !looking(frame,edge.rightTip,time))
            val target = vertices.pick(frame,time,session,scene.value.completedPaths,edge.ownTip,allowGaze)
            if (target != null) {
                if (vertices.begin(target,sample,requireNotNull(frame.head).pose.position,session.settings.mode)) {
                    notice = ""
                    revision++
                    report("Vertex captured; mode=${session.settings.mode} saved=${target.key.recordId != null} remote=${target.remote}")
                    render()
                }
                return
            }
        }
        if (!eligible) return
        val captured = if (selection.method == InputMethod.TOUCH) {
            val point = edge.rightTip ?: return
            LiveAimSnapshot(frame.epoch, InputSource.RIGHT_HAND, InputMethod.TOUCH, sample.atMs, point = point)
        } else {
            validAim(frame, selection, now)?.takeIf { it.hit != null && it.point != null &&
                (!it.duplicate || session.settings.mode != MeasureMode.DISTANCE) } ?: return
        }
        val active = sessions.state.value
        val handle = if (active.settings.mode == MeasureMode.DISTANCE && active.draft.points.isEmpty())
            editing.closest(active.lines, captured) ?: editing.closest(active.lines, validAim(frame, selection, now))
            else null
        if (handle == null && !looking(frame, captured.point, now)) {
            if (path) report("Path press ignored; gaze=false")
            return
        }
        // Identify the handle BEFORE any sensor reprojection or eye check. Never turn a missed
        // or disappearing edit target into an instruction to create a new measurement.
        mark = candidate.copy(captured = captured, hand = sample.hand, editHandle = handle,
            center = sample.pinchCenter?.takeIf { it.isFinite() && sample.hand == PinchHand.RIGHT &&
                selection.method == InputMethod.TOUCH && handle == null })
    }

    private fun startGesture(cursor: LiveAimSnapshot, press: PendingMark) {
        val hand = press.hand ?: return
        val position = cursor.point ?: return
        val session = sessions.state.value
        val mode = session.settings.mode
        // For paths the actual pinch frame already passed the eye test. During
        // the panel grace period the eyes may have moved to the next corner.
        if (press.editHandle == null && !permittedTarget(cursor,mode != MeasureMode.DISTANCE)) return
        if (mode != MeasureMode.DISTANCE) {
            val phase = edges.phase(hand,clock())
            if (phase == InputEdgeTriggerUseCase.Phase.LOST ||
                session.draft.epoch?.let { it != cursor.epoch } == true ||
                session.draft.points.size >= mode.maxPoints) return
            // A press and a release are separate vertices. Pressing directly on
            // an existing corner is also a valid way to resume drawing from it.
            if (sessions.add(cursor)) {
                notice = ""
                report("Path point; mode=$mode edge=press count=${sessions.state.value.draft.points.size}")
            }
            if (phase == InputEdgeTriggerUseCase.Phase.HELD &&
                sessions.state.value.draft.points.size < mode.maxPoints) {
                hold = Hold(hand,press.atMs,cursor.epoch,cursor.method,position,null,null,cursor,press.center,mode)
            }
            return
        }
        if (session.draft.points.isNotEmpty()) {
            commit(cursor)
            return
        }
        val handle = press.editHandle ?: editing.closest(session.lines, cursor)
        val original = session.lines.find { it.ink == handle?.ink }
        if (original == null) {
            if (press.editHandle != null) return
            if (session.availableInk == null) {
                announce("已满 8 条。在记录里移除一条，或撤回。")
                return
            }
        }
        // A distance stroke owns its temporary start. Never write half a line to the
        // session: release commits both ends together; any cancellation drops both.
        if (edges.phase(hand, clock()) == InputEdgeTriggerUseCase.Phase.HELD) {
            notice = ""
            hold = Hold(hand, press.atMs, cursor.epoch, cursor.method, position, handle, original,
                cursor, press.center.takeIf { original == null })
        }
    }

    private fun updateHold(frame: TrackingFrame, selection: InputEdgeTriggerUseCase.Selection, now: Long) {
        val action = hold ?: return
        if (frame.epoch != action.epoch || action.method != selection.method || page != MeasurePage.MEASURE ||
            action.mode != sessions.state.value.settings.mode ||
            !frame.active || frame.head?.fresh(now) != true || frame.permissions.hand != PermissionState.GRANTED ||
            !action.editing && frame.permissions.eye != PermissionState.GRANTED) {
            hold = null
            return
        }
        when (edges.phase(action.hand, now)) {
            InputEdgeTriggerUseCase.Phase.LOST -> hold = null
            InputEdgeTriggerUseCase.Phase.HELD -> {
                val cursor = validAim(frame, selection, now)?.takeIf { it.source == InputSource.RIGHT_HAND }
                val p = cursor?.point
                if (p == null) {
                    // Drop an interrupted grip rather than committing an old position.
                    hold = null
                    return
                }
                if (action.mode != MeasureMode.DISTANCE) {
                    action.last = cursor
                    return
                }
                val inFocus = looking(frame, p, now)
                val travel = p.distanceTo(action.start)
                if (!inFocus || travel > STILL_RADIUS_M) action.mayLock = false
                if (travel >= DRAG_THRESHOLD_M) action.moved = true
                if (action.editing && action.moved && !action.locked) action.mayLock = false
                action.last = cursor
                if (!action.mayLock && action.locked) {
                    hold = null
                    return
                }
                if (action.mayLock && now - action.at >= LOCK_MS) {
                    if (action.original == null || action.handle == null) {
                        action.startLocked = true
                        action.mayLock = false
                        return
                    }
                    val changed = sessions.toggleLock(action.original, action.handle.first)
                    // Consume the pinch. Unlocking and moving require separate gestures.
                    invalidateAim()
                    if (changed) announce(if (action.locked) "已解锁，重新捏住可移动" else "位置已锁定 · 静止长按可解锁")
                }
            }
            InputEdgeTriggerUseCase.Phase.RELEASED -> {
                hold = null
                val end = action.last.point ?: return
                if (action.locked || now - action.last.sampledAtMs !in 0..PoseSample.MAX_POSE_AGE_MS ||
                    !action.last.depthFresh(frame, now)) return
                if (action.mode != MeasureMode.DISTANCE) {
                    // Keep the pre-opening cursor. A quick tap is one point, not a
                    // pair made by the fingertip springing forward on release.
                    if (end.distanceTo(action.start) >= EndpointSnapUseCase.DUPLICATE_M &&
                        commit(action.last)) {
                        report("Path point; mode=${action.mode} edge=release count=${sessions.state.value.draft.points.size}")
                    }
                    return
                }
                if (action.original != null && action.handle != null) {
                    val changed = editing.move(action.original, action.handle.first, end, action.last.link)
                    if (action.moved && changed != null && action.start.distanceTo(end) >= .003f &&
                        sessions.moveLine(action.original, changed)) {
                        invalidateAim()
                        announce("端点已移动")
                    }
                } else {
                    // Gaze was checked at pickup. Releasing does not need another click
                    // or a second gaze check, and never samples the opening finger.
                    val ink = sessions.state.value.availableInk ?: return
                    val line = Span(ink, action.start, end, action.epoch, startLocked = action.startLocked,
                        startLink = action.first.link.takeUnless { action.startLocked }, endLink = action.last.link)
                    val added = sessions.addLine(line)
                    report("Stroke released; committed=$added")
                    invalidateAim()
                }
            }
        }
    }

    private fun permittedTarget(target: LiveAimSnapshot, gazeCheckedAtPress: Boolean = false): Boolean {
        val frame = tracking.frames.value
        val now = clock()
        return page == MeasurePage.MEASURE && !showingClear && !hover && permissionPending == null &&
            !panelGrab.held && target.epoch == frame.epoch && now - target.sampledAtMs in 0..PoseSample.MAX_POSE_AGE_MS &&
            target.depthFresh(frame, now) && frame.permissions.eye == PermissionState.GRANTED &&
            (gazeCheckedAtPress || looking(frame, target.point, now))
    }

    private fun LiveAimSnapshot.depthFresh(frame: TrackingFrame, now: Long): Boolean =
        hit?.source != SurfaceSource.DEPTH || (frame.permissions.space == PermissionState.GRANTED &&
            frame.surfaces == SurfaceAvailability.AVAILABLE && depthStartedAt != null &&
            now - depthStartedAt in 0..DepthMeshUseCase.MAX_AGE_MS)

    private fun canConfirmSensor(mark: PendingMark): Boolean {
        val frame = tracking.frames.value
        val now = clock()
        return page == MeasurePage.MEASURE && !showingClear && permissionPending == null &&
            !hover &&
            mark.epoch == frame.epoch &&
            now - mark.atMs in 0..PoseSample.MAX_POSE_AGE_MS && selected(frame, now).source == mark.source
    }

    private fun validAim(frame: TrackingFrame, select: InputEdgeTriggerUseCase.Selection, now: Long): LiveAimSnapshot? =
        aim?.takeIf {
            frame.active && page == MeasurePage.MEASURE && !showingClear &&
                it.epoch == frame.epoch && it.source == select.source && it.method == select.method &&
                it.depthFresh(frame, now) &&
                (it.method != InputMethod.RAY || frame.permissions.space == PermissionState.GRANTED &&
                    frame.surfaces == SurfaceAvailability.AVAILABLE) &&
                now - it.sampledAtMs in 0..PoseSample.MAX_POSE_AGE_MS &&
                now - (frame.head?.atMs ?: Long.MIN_VALUE / 2) in 0..PoseSample.MAX_POSE_AGE_MS &&
                suppressedSample?.let { (epoch, at) -> epoch != frame.epoch || it.sampledAtMs > at } != false
        }

    private fun tryAdd() {
        val frame = tracking.frames.value
        val now = clock()
        val current = validAim(frame, selected(frame, now), now) ?: return
        commit(current)
    }

    private fun commit(current: LiveAimSnapshot): Boolean {
        if (!permittedTarget(current)) return false
        if (sessions.add(current)) {
            // If room geometry arrived mid-span, don't silently switch a touch draft to a ray.
            if (current.method == InputMethod.TOUCH && sessions.state.value.settings.method != current.method) {
                sessions.settings { it.copy(method = current.method) }
            }
            suppressedSample = current.epoch to current.sampledAtMs
            invalidateAim()
            return true
        }
        return false
    }

    private fun save() {
        if (page != MeasurePage.MEASURE || showingClear) return
        val frame = tracking.frames.value
        if (!frame.active || frame.head?.fresh(clock()) != true) return
        val session = sessions.state.value
        val readout = calculator(session.settings.mode, session.draft.points).readout ?: return
        if (sessions.save(frame.epoch, readout)) {
            suppressPose()
            invalidateAim()
            report("Path finished; mode=${session.settings.mode} count=${session.draft.points.size}")
            announce("已完成并保留 · 捏合另起一条，撤回可继续编辑")
        }
    }

    private fun announce(value: String) {
        notice = value
        noticeAt = clock()
    }

    private var formattedLines = emptyList<DimensionLabel>()
    private var previousLines: List<Span>? = null
    private var previousUnit: MeasureUnit? = null

    /** Keep formatted readouts separate from the draft. History is newest first.
     * Only reuse an older colour when the eight existing attachments are full. */
    private fun refreshPaths(session: MeasurementSession, epoch: Long, unit: MeasureUnit) {
        val mode = session.settings.mode
        if (historyInput === session.history && historyUnit == unit &&
            historyEpoch == epoch && historyMode == mode) return
        val savedPaths = if (mode == MeasureMode.DISTANCE) emptyList() else
            session.history.filter { it.epoch == epoch && it.mode == mode }
        val colors = LineInk.entries
        pathInk = colors[savedPaths.size % colors.size]
        completedPaths = savedPaths.take(colors.size).mapIndexed { i, record ->
            CompletedPath(colors[(savedPaths.lastIndex-i) % colors.size],record)
        }
        formattedHistory = session.history.map { saved ->
            val formatted = presenter.format(saved.readout, unit)
            HistoryRow(saved.id, saved.mode.modeLabel, formatted.first, formatted.second)
        }
        completedLabels = completedPaths.map { path ->
            DimensionLabel(path.ink,formattedHistory.first { it.id == path.record.id }.value)
        }
        historyInput = session.history
        historyUnit = unit
        historyEpoch = epoch
        historyMode = mode
    }

    private fun render() {
        val now = clock()
        val frame = tracking.frames.value
        val selection = selected(frame, now)
        val session = vertices.preview ?: sessions.state.value
        val settings = session.settings
        val distance = settings.mode == MeasureMode.DISTANCE
        val stroke = hold?.takeIf { distance && !it.editing }
        val draft = if (stroke == null) session.draft else
            MeasureDraft(listOf(stroke.start),stroke.epoch,stroke.startLocked)
        val measuring = page == MeasurePage.MEASURE && !showingClear
        val aligned = draft.epoch == null || draft.epoch == frame.epoch
        val located = frame.active && frame.head?.fresh(now) == true
        val wrist = panelWrist(frame, now)
        val live = validAim(frame, selection, now)?.takeIf { aligned }
        val free = session.availableInk
        val full = draft.points.size >= settings.mode.maxPoints || (distance && free == null)
        val eyeGranted = frame.permissions.eye == PermissionState.GRANTED
        val gazeOnPoint = looking(frame, live?.point, now)
        val canPreview = measuring && aligned && !full && live?.point != null && !live.duplicate &&
            hold?.handle == null && !endpoints.busy && !vertices.busy
        val canAdd = canPreview && gazeOnPoint && !hover
        val confirmed = calculator(settings.mode, draft.points)
        val area = settings.mode == MeasureMode.AREA
        val drawingSegment = distance || hold?.mode == settings.mode
        val preview = if (canPreview && drawingSegment)
            calculator(settings.mode, draft.points + requireNotNull(live?.point)) else null
        // A bad provisional point must never replace a valid closing edge.
        val previewSegment = drawingSegment && (!area || draft.points.size < 3 ||
            preview?.readout is MeasureReadout.Area)
        val closedArea = area && aligned && located && draft.points.size >= 3
        val invalidArea = closedArea && confirmed.readout == null
        val boundaryStatus = if (closedArea && !vertices.busy)
            "Area closed; count=${draft.points.size} issue=${confirmed.issue ?: "none"}" else ""
        if (boundaryStatus != lastAreaStatus) {
            if (boundaryStatus.isNotEmpty()) report(boundaryStatus)
            lastAreaStatus = boundaryStatus
        }
        val unit = settings.unit
        refreshPaths(session,frame.epoch,unit)
        val reserveInk = completedPaths.size == LineInk.entries.size && draft.points.isNotEmpty()
        val paths = when {
            !located -> emptyList()
            reserveInk -> completedPaths.dropLast(1)
            else -> completedPaths
        }
        val latest = paths.firstOrNull()?.record?.takeIf { draft.points.isEmpty() }
        val vertex = vertices.selected ?: if (!distance && located && measuring && !hover && hold == null &&
            !panelGrab.hot(now) && permissionPending == null) {
            val tip = frame.rightIndexTip?.takeIf { it.fresh(now) }?.pose?.position
            vertices.pick(frame,now,session,paths,tip,selection.method == InputMethod.RAY || !gazeOnPoint)?.key
        } else null
        val moving = hold?.takeIf { it.handle != null }
        val hovered = if (distance && draft.points.isEmpty()) editing.closest(session.lines, live) else null
        val eyeHandle = if (measuring && distance && draft.points.isEmpty() && !hover && !panelGrab.hot(now))
            editing.gaze(session.lines,frame,now) else null
        val rightGrab = endpoints.held(PinchHand.RIGHT)
        val leftGrab = endpoints.held(PinchHand.LEFT)
        val handle = rightGrab ?: leftGrab ?: moving?.handle ?: hovered ?: endpoints.near(PinchHand.RIGHT,now)
            ?: endpoints.near(PinchHand.LEFT,now) ?: eyeHandle
        val lockedHandle = handle != null && session.lines.any { it.ink == handle.ink && it.locked(handle.first) }
        val holdingStill = hold?.takeIf { it.mayLock && gazeOnPoint }
        val progress = if (endpoints.busy) endpoints.progress(now) else
            holdingStill?.let { ((now - it.at).toFloat() / LOCK_MS).coerceIn(0f, 1f) } ?: 0f
        val edited = endpointPreview ?: moving?.takeUnless { !it.moved || it.locked }?.let { action ->
            val line = action.original ?: return@let null
            editing.move(line, requireNotNull(action.handle).first, action.last.point ?: return@let null)
        }
        val lines = if (edited == null) session.lines else session.lines.map { if (it.ink == edited.ink) edited else it }
        val visibleLines = if (distance && located) lines else emptyList()
        val last = if (distance && aligned && draft.points.isEmpty()) edited ?: lines.lastOrNull() else null
        val reading = when {
            !located || !aligned -> null
            last != null -> calculator(MeasureMode.DISTANCE, listOf(last.start, last.end)).readout
            latest != null -> latest.readout
            else -> preview?.readout ?: confirmed.readout
        }
        val detail = reading?.let { presenter.format(it, unit) }
        val (status, guide) = presenter.context(selection.status)
        val contextNotice = notice.takeIf { now - noticeAt in 0..1_800L && it.isNotBlank() }
        val snapReady = settings.surfaceSnap && frame.permissions.space == PermissionState.GRANTED &&
            frame.surfaces == SurfaceAvailability.AVAILABLE
        val snapLabel = when {
            !settings.surfaceSnap || frame.permissions.space != PermissionState.GRANTED -> "实时吸附"
            frame.surfaces == SurfaceAvailability.WAITING -> "深度等待"
            !snapReady -> "深度不可用"
            live?.hit != null -> "已贴面"
            else -> "吸附开"
        }
        val nextPoint = if (draft.points.isEmpty()) "起点" else if (distance) "终点" else "下一点"
        val hint = when {
            vertices.busy -> "已抓住测点 · 移动手，松开放下"
            invalidArea -> presenter.issueText(confirmed.issue,MeasureMode.AREA)
            vertex != null -> "右手捏住拖动测点 · 左手捏合继续画"
            rightGrab != null && leftGrab != null -> "双手调整两个端点 · 松开固定"
            endpoints.busy && lockedHandle -> "端点已锁定 · 注视并静止捏住可解锁"
            endpoints.busy -> "已抓住端点 · 移动手，松开放下"
            panelGrab.held -> "已抓住面板 · 移动手，松开固定"
            panelGrab.hot(now) -> "捏住图标拖动 · 可前后推拉"
            !aligned -> "定位已变化，先撤回原来的点"
            stroke != null -> if (stroke.startLocked) "起点已锁定 · 继续拉线，松开结束" else "正在拉线 · 松开结束"
            lockedHandle -> "已锁定 · 看着端点静止长按解锁"
            moving?.editing == true -> "正在拖动 · 松手放下，无需持续注视"
            eyeHandle != null && handle == eyeHandle && hovered == null -> "已瞄准端点 · 在空中捏住拖动"
            handle != null && moving == null -> "捏住就能拖动 · 注视并长按锁定"
            !eyeGranted -> "先点「允许眼动」。仅在看着指尖落点时创建点。"
            frame.gaze?.fresh(now) != true -> "等待眼动 · 请睁眼注视落点"
            live?.point != null && !gazeOnPoint -> "请看着右手圆环，变亮后捏合"
            holdingStill != null && now - holdingStill.at >= 240 -> if (lockedHandle) "继续捏住不动，直到解锁" else "继续捏住不动，直到锁定"
            moving != null -> "移到新位置松开 · 捏住不动可锁定"
            distance && free == null -> "已满 8 条，仍可拖动端点或撤回"
            settings.method == InputMethod.RAY && frame.surfaces != SurfaceAvailability.AVAILABLE ->
                "等待实时深度，请停稳头部或改用直触"
            selection.source == null -> guide
            live?.closesArea == true && confirmed.readout != null -> "已闭合，可完成保存"
            live?.duplicate == true -> "离上一个点太近，请移动指尖"
            live?.method == InputMethod.RAY && live.point == null -> "未命中表面，请换个角度或改用直触"
            full -> if (confirmed.readout != null) "可完成保存，或撤回最后一点" else
                presenter.issueText(confirmed.issue, settings.mode)
            preview?.issue != null && preview.issue != MeasurementIssue.TOO_FEW_POINTS ->
                presenter.issueText(preview.issue, settings.mode)
            selection.source == InputSource.RIGHT_CONTROLLER -> "对准$nextPoint，按 A 确认"
            selection.source == InputSource.HEAD_GAZE -> "请抬起右手，注视落点后捏合"
            distance && draft.points.isEmpty() -> "注视起点捏住拉线 · 松开结束"
            closedArea -> "已闭合 · 可继续加点，或点「完成」保留"
            !distance && hold != null -> "看着下一点，移动后松开落点"
            !distance && latest != null -> "捏合另起一条 · 撤回可继续编辑"
            !distance -> "看着圆环，捏下和松开都能落点"
            draft.startLocked -> "起点已锁定，看向终点再捏合"
            else -> "注视$nextPoint，捏合确认 · 长按锁定"
        }
        if (previousLines !== lines || previousUnit != unit) {
            formattedLines = lines.map { DimensionLabel(it.ink, calculator.length(it.length, unit)) }
            previousLines = lines
            previousUnit = unit
        }
        val labels = when {
            !located -> emptyList()
            !distance -> {
                val finished = if (reserveInk) completedLabels.dropLast(1) else completedLabels
                if (draft.points.isEmpty() || detail == null) finished
                else finished + DimensionLabel(pathInk, detail.first, preview = preview?.readout != null)
            }
            preview?.readout != null && free != null && detail != null ->
                formattedLines + DimensionLabel(free, detail.first, preview = true)
            else -> formattedLines
        }
        val tracked = freshBodies(frame, now)?.bodies
        val attached = session.lines.filter { it.attached }.mapTo(mutableSetOf()) { it.ink }
        val following = session.lines.filter { line ->
            line.epoch == frame.epoch && tracked != null && (line.startLink?.id?.let(tracked::containsKey) == true ||
                line.endLink?.id?.let(tracked::containsKey) == true)
        }.mapTo(mutableSetOf()) { it.ink }
        val recovering = session.lines.filter { line ->
            line.ink !in following && line.epoch == frame.epoch && listOfNotNull(line.startLink,line.endLink).any {
                lastSeen[it.id]?.let { at -> now - at in 0..DepthObjectTracker.RECOVERY_MS } == true
            }
        }.mapTo(mutableSetOf()) { it.ink }
        _state.value = MeasureUiState(
            settings, page, selection.status, status, contextNotice ?: hint,
            "眼动：" + presenter.permission(frame.permissions.eye) +
                "  ·  手追：" + presenter.permission(frame.permissions.hand) +
                "  ·  深度：" + presenter.permission(frame.permissions.space),
            eyeGranted = eyeGranted, attached = attached, following = following, bindingInk = binding?.line?.ink,
            recovering = recovering, alignedTargets = boundBaseline.keys.intersect(following),
            historyNotice = when {
                binding != null -> "贴物中 · 移开手，看着盒子正面"
                recovering.isNotEmpty() -> "正在找回 · 线留在原位，请露出盒子边缘"
                else -> contextNotice
            },
            panelPinned = wrist == null, gripFocused = panelGrab.hot(now), gripHeld = panelGrab.held,
            permissionBusy = permissionPending != null,
            rayEnabled = frame.permissions.space == PermissionState.GRANTED &&
                frame.surfaces == SurfaceAvailability.AVAILABLE,
            touchEnabled = true, effectiveMethod = selection.method, canAdd = canAdd,
            canUndo = measuring && (draft.points.isNotEmpty() || distance && session.canUndoLine || latest != null),
            canSave = measuring && aligned && located && confirmed.readout != null,
            canClear = session.hasContent, canUseTouch = selection.canUseTouch, canUseGaze = selection.canUseGaze,
            showClearDialog = showingClear, draftCount = draft.points.size, history = formattedHistory,
            completedPointCount = latest?.points?.size ?: 0,
            readout = DisplayReadout(settings.mode.metricLabel, detail?.first ?: "—", detail?.second.orEmpty(), hint),
            labels = labels, lines = formattedLines, nextInk = if (distance) free else pathInk,
            snapLabel = snapLabel, snapReady = snapReady,
        )
        _scene.value = MeasureSceneFrame(
            atMs = now, epoch = frame.epoch,
            head = frame.head?.takeIf { it.fresh(now) }?.pose,
            leftWrist = wrist,
            leftController = frame.leftController?.takeIf { it.fresh(now) }?.pose,
            placement = settings.placement, mode = settings.mode, unit = settings.unit,
            points = if (located && aligned) draft.points else emptyList(),
            aim = live.takeUnless { full && handle == null || moving != null || endpoints.busy ||
                vertices.busy || panelGrab.hot(now) },
            lines = visibleLines, nextInk = if (distance) free else pathInk,
            completedPaths = paths, previewSegment = previewSegment, highlightedVertex = vertex,
            handle = handle, secondHandle = leftGrab.takeIf { rightGrab != null }, gazeOnPoint = gazeOnPoint,
            gripBodyHeightDp = when {
                wrist != null || showingClear -> 0
                page == MeasurePage.MEASURE -> 314
                else -> 478
            },
            draftLocked = draft.startLocked, lockProgress = progress,
        )
    }

    companion object {
        private const val LOCK_MS = EndpointGrabUseCase.LOCK_MS
        private const val STILL_RADIUS_M = .016f
        private const val DRAG_THRESHOLD_M = .009f
        private const val SENSOR_ALIGNMENT_MS = 35L
        private const val PANEL_GRACE_MS = 48L
    }
}
