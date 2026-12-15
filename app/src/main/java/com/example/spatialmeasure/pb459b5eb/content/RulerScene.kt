package com.example.spatialmeasure.pb459b5eb.content

import android.os.SystemClock
import android.util.Log
import com.example.spatialmeasure.pb459b5eb.domain.usecase.PanelGrabUseCase
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import com.example.spatialmeasure.pb459b5eb.domain.usecase.PanelPoseUseCase
import com.example.spatialmeasure.pb459b5eb.domain.usecase.RulerGeometryUseCase
import com.example.spatialmeasure.pb459b5eb.domain.usecase.RulerGeometryUseCase.Kind
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.math.pow

/** One identity Stage owner. The tracked world points are siblings, never children of the control panel. */
internal class RulerScene {
    private val geometry = RulerGeometryUseCase()
    private val positioning = PanelPoseUseCase()
    private var anchor: PanelPoseUseCase.State? = null
    private var root: Entity? = null
    private lateinit var controls: Entity
    private var readouts = emptyMap<LineInk, Entity>()
    private var pools = emptyMap<Pair<Boolean, LineInk?>, Pool>()
    private var previous: MeasureSceneFrame? = null
    private var wristScale = .44f
    private var panelMode = ""
    private var modeOrigin: Vec3? = null
    private var motionVerified = false
    private var nextCheck = 0L
    private var reportedFocus = false
    private var lastNativeMove = -1000L

    fun dragPanel(delta: Vec3) {
        val current = anchor ?: return
        val head = previous?.head?.position ?: return
        val next = positioning.drag(current, delta, head)
        anchor = next
        val now = SystemClock.elapsedRealtime()
        if (next.pose.position != current.pose.position && now - lastNativeMove > 800) {
            Log.i("SpatialRuler", "Icon drag via spatial pointer")
            lastNativeMove = now
        }
    }

    fun setPanelWidth(widthM: Float) {
        if (widthM.isFinite() && widthM > 0f) wristScale = .184f / widthM
    }

    fun attach(content: SpatialViewContent, controls: Entity, readouts: Map<LineInk, Entity>) {
        dispose()
        val world = Entity().apply { setName("spatial_ruler_world") }
        content.addEntity(world)
        root = world
        this.controls = controls
        this.readouts = readouts
        world.addChild(controls)
        readouts.values.forEach { world.addChild(it); it.enabled = false }
        val bar = MeshResource.createBox(Vector3(1f))
        val dot = MeshResource.createSphere(.5f)
        fun ink(argb: Long) = UnlitMaterial.create().apply {
            fun channel(bits: Int): Float {
                val s = ((argb shr bits) and 255L) / 255f
                return if (s <= .04045f) s / 12.92f else ((s + .055f) / 1.055f).pow(2.4f)
            }
            setBaseColor(Color4(channel(16), channel(8), channel(0), 1f))
        }
        pools = buildMap {
            for (color in LineInk.entries + listOf(null)) {
                val material = ink(color?.let(RulerPalette::line) ?: RulerPalette.Night)
                put(false to color, Pool(world, bar, material))
                put(true to color, Pool(world, dot, material))
            }
        }
        update(MeasureSceneFrame())
    }

    fun update(frame: MeasureSceneFrame, grab: PanelGrabUseCase? = null) {
        val world = root ?: return
        val now = SystemClock.elapsedRealtime()
        val stale = now - frame.atMs > PoseSample.MAX_POSE_AGE_MS
        val sameFrame = previous === frame
        if (frame.epoch != previous?.epoch) {
            anchor = null
            panelMode = ""
        }
        previous = frame
        val head = frame.head.takeUnless { stale }
        // Hover suppresses measuring in the ViewModel, not wrist motion. Even a stationary
        // measurement frame can have a new pointer delta or a final release to render.
        val automatic = positioning.advance(anchor, frame.placement, head,
            frame.leftWrist.takeUnless { stale }, frame.leftController.takeUnless { stale }, now)
        val command = grab?.positionForRender()
        val panel = if (command != null && head != null) positioning.pin(automatic, command, head.position)
            else automatic
        checkPanelMotion(when {
            head == null -> "WAIT"
            grab?.held == true -> "DRAG"
            panel.lastHandTarget != null -> "WRIST"
            frame.placement == PanelPlacement.FIXED -> "FIXED"
            else -> "PIN"
        }, now)
        anchor = panel
        val distance = head?.position?.distanceTo(panel.pose.position) ?: .5f
        val factor = if (panel.lastHandTarget != null) wristScale
            else wristScale * (distance / .65f).coerceIn(1f, 2.7f)
        controls.pose(world, panel.pose.copy(scale = Vec3.ONE * factor))
        if (grab != null) {
            grab.target = if (frame.gripBodyHeightDp > 0 && head != null && panel.lastHandTarget == null)
                PanelGrabUseCase.Target(frame.epoch, panel.pose, .184f * factor / wristScale, frame.gripBodyHeightDp, now)
            else null
            if (!reportedFocus && grab.hot(now)) {
                reportedFocus = true
                Log.i("SpatialRuler", "Icon targeted")
            }
        }
        if (sameFrame && !stale) return
        pools.values.forEach { it.begin() }
        if (head != null) {
            val layout = geometry(frame)
            for (mark in layout.marks) {
                val round = mark.kind == Kind.ENDPOINT || mark.kind == Kind.HALO
                pools.getValue(round to mark.ink).place(mark.pose)
            }
            for ((ink, entity) in readouts) {
                val label = layout.labels.firstOrNull { it.ink == ink }
                if (entity.enabled != (label != null)) entity.enabled = label != null
                if (label != null) {
                    // Slight view-ray bias to avoid depth fighting; the projected center stays on the line.
                    val center = label.center.lerp(head.position, .009f)
                    entity.pose(world, TransformPose(center, positioning.facePanelAtHead(center, head.position),
                        Vec3.ONE * label.scale))
                }
            }
        } else readouts.values.forEach { if (it.enabled) it.enabled = false }
        pools.values.forEach { it.end() }
    }

    // Check the actual attachment origin on a later frame, not merely the requested
    // pose. Record transitions/thresholds only, never hand, gaze or room coordinates.
    private fun checkPanelMotion(mode: String, now: Long) {
        if (panelMode != mode) {
            if (panelMode == "DRAG") Log.i("SpatialRuler", "Icon grip released; moved=$motionVerified")
            panelMode = mode
            modeOrigin = null
            motionVerified = false
            reportedFocus = false
            nextCheck = now
            Log.i("SpatialRuler", "Panel mode=$mode")
            return
        }
        if (motionVerified || now < nextCheck || mode != "WRIST" && mode != "DRAG") return
        val expected = anchor?.pose?.position ?: return
        nextCheck = now + 50L
        val actual = controls.convertPositionTo(Vector3.ZERO, null).let { Vec3(it.x, it.y, it.z) }
        if (actual.distanceTo(expected) > .005f) return
        val start = modeOrigin
        if (start == null) modeOrigin = actual
        else if (actual.distanceTo(start) > .018f) {
            motionVerified = true
            Log.i("SpatialRuler", "Panel transform moved; mode=$mode")
        }
    }

    fun dispose() {
        root?.removeFromParent()
        root = null
        readouts = emptyMap()
        pools = emptyMap()
        previous = null
        anchor = null
        panelMode = ""
    }

    // Unit box and sphere resources live for one Stage; grow each instance pool only to its high-water mark.
    private class Pool(val world: Entity, val mesh: MeshResource, val material: UnlitMaterial) {
        val entities = mutableListOf<Entity>()
        var count = 0
        var visible = 0
        fun begin() { count = 0 }
        fun place(pose: TransformPose) {
            if (count == entities.size) {
                val entity = Entity()
                entity.components.set(ModelComponent(mesh, material))
                world.addChild(entity)
                entities.add(entity)
            }
            val entity = entities[count]
            if (count >= visible) entity.enabled = true
            entity.pose(world, pose)
            count++
        }
        fun end() {
            for (i in count until visible) entities[i].enabled = false
            visible = count
        }
    }
}

private fun Entity.pose(world: Entity, pose: TransformPose) {
    val p = pose.position
    val q = pose.rotation
    val scale = pose.scale
    components[TransformComponent::class.java]?.apply {
        position = world.convertPositionFrom(Vector3(p.x, p.y, p.z), null)
        quaternion = world.convertRotationFrom(Quat(q.x, q.y, q.z, q.w), null)
        scaleVector = Vector3(scale.x, scale.y, scale.z)
    }
}
