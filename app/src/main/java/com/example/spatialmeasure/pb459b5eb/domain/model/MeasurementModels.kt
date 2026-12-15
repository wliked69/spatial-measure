package com.example.spatialmeasure.pb459b5eb.domain.model

enum class MeasureMode(val maxPoints: Int) { DISTANCE(2), POLYLINE(32), AREA(32) }
enum class InputMethod { RAY, TOUCH }
enum class MeasureUnit(val symbol: String, val unitsPerMetre: Double, val decimals: Int) {
    M("m", 1.0, 2), CM("cm", 100.0, 1), MM("mm", 1000.0, 0), FT("ft", 1.0 / 0.3048, 2),
}
enum class PanelPlacement { FIXED, HAND }
enum class LineInk(val title: String) {
    MINT("薄荷绿"), TANGERINE("橙色"), LILAC("紫罗兰"), LIME("青柠绿"),
    CORAL("珊瑚红"), SKY("天蓝"), GOLD("金黄"), ORCHID("兰花粉"),
}

data class Span(val ink: LineInk, val start: Vec3, val end: Vec3, val epoch: Long,
    val startLocked: Boolean = false, val endLocked: Boolean = false,
    val startLink: BodyLink? = null, val endLink: BodyLink? = null,
) {
    fun locked(first: Boolean) = if (first) startLocked else endLocked
    val attached get() = startLink?.id?.let { it > 0L } == true || endLink?.id?.let { it > 0L } == true
    fun toggleLock(first: Boolean) = if (first) copy(startLocked = !startLocked, startLink = null)
        else copy(endLocked = !endLocked, endLink = null)
    val length get() = start.distanceTo(end)
    fun moving(first: Boolean, point: Vec3, link: BodyLink? = null) =
        if (first) copy(start = point, startLink = link) else copy(end = point, endLink = link)
}

data class Handle(val ink: LineInk, val first: Boolean)
enum class MeasurementIssue { TOO_FEW_POINTS, INVALID_POINT, DUPLICATE, NON_PLANAR, SELF_INTERSECTION, DEGENERATE }

sealed interface MeasureReadout {
    data class Distance(val metres: Float, val horizontalM: Float, val verticalM: Float) : MeasureReadout
    data class Polyline(val segmentsM: List<Float>, val totalM: Float) : MeasureReadout
    data class Area(val squareMetres: Float, val perimeterM: Float, val normal: Vec3) : MeasureReadout
}

data class MeasurementResult(val readout: MeasureReadout? = null, val issue: MeasurementIssue? = null)

data class MeasureDraft(val points: List<Vec3> = emptyList(), val epoch: Long? = null,
    val startLocked: Boolean = false, val startLink: BodyLink? = null)

data class SavedMeasurement(
    val id: Long,
    val mode: MeasureMode,
    val points: List<Vec3>,
    val epoch: Long,
    val readout: MeasureReadout,
)

data class SessionSettings(
    val mode: MeasureMode = MeasureMode.DISTANCE,
    val method: InputMethod = InputMethod.TOUCH,
    val unit: MeasureUnit = MeasureUnit.CM,
    val placement: PanelPlacement = PanelPlacement.HAND,
    val nextInk: LineInk = LineInk.MINT,
    val surfaceSnap: Boolean = true,
)

data class MeasurementSession(
    val settings: SessionSettings = SessionSettings(),
    val drafts: Map<MeasureMode, MeasureDraft> = emptyMap(),
    val history: List<SavedMeasurement> = emptyList(),
    val lines: List<Span> = emptyList(),
    val canUndoLine: Boolean = false,
) {
    val draft get() = drafts[settings.mode] ?: MeasureDraft()
    val hasContent get() = lines.isNotEmpty() || history.isNotEmpty() || drafts.values.any { it.points.isNotEmpty() }
    val availableInk: LineInk? get() = settings.nextInk.takeIf { preferred -> lines.none { it.ink == preferred } }
        ?: LineInk.entries.firstOrNull { ink -> lines.none { it.ink == ink } }
}
