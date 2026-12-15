package com.example.spatialmeasure.pb459b5eb.ui.measure

import com.example.spatialmeasure.pb459b5eb.domain.model.*

enum class MeasurePage { MEASURE, OPTIONS, HISTORY, PERMISSIONS }

data class DisplayReadout(
    val label: String = "空间直距",
    val value: String = "—",
    val detail: String = "当前不会记录测点。",
    val hint: String = "",
)

data class HistoryRow(val id: Long, val label: String, val value: String, val detail: String)
data class DimensionLabel(val ink: LineInk, val text: String, val preview: Boolean = false)

data class MeasureUiState(
    val settings: SessionSettings = SessionSettings(),
    val page: MeasurePage = MeasurePage.MEASURE,
    val status: TrackingStatus = TrackingStatus.TRACKING_WAIT,
    val contextLabel: String = "追踪未就绪",
    val contextGuide: String = "抬起右手，伸出食指，等待指尖出现圆环。",
    val permissionSummary: String = "眼动 / 手追 / 实时深度：待检查",
    val permissionBusy: Boolean = false,
    val eyeGranted: Boolean = false,
    val panelPinned: Boolean = false,
    val gripFocused: Boolean = false,
    val gripHeld: Boolean = false,
    val attached: Set<LineInk> = emptySet(),
    val following: Set<LineInk> = emptySet(),
    val alignedTargets: Set<LineInk> = emptySet(),
    val recovering: Set<LineInk> = emptySet(),
    val bindingInk: LineInk? = null,
    val historyNotice: String? = null,
    val rayEnabled: Boolean = false,
    val touchEnabled: Boolean = false,
    val effectiveMethod: InputMethod = InputMethod.TOUCH,
    val canAdd: Boolean = false,
    val canUndo: Boolean = false,
    val canSave: Boolean = false,
    val canClear: Boolean = false,
    val canUseTouch: Boolean = false,
    val canUseGaze: Boolean = false,
    val showClearDialog: Boolean = false,
    val draftCount: Int = 0,
    val completedPointCount: Int = 0,
    val history: List<HistoryRow> = emptyList(),
    val readout: DisplayReadout = DisplayReadout(),
    val labels: List<DimensionLabel> = emptyList(),
    val lines: List<DimensionLabel> = emptyList(),
    val nextInk: LineInk? = LineInk.MINT,
    val snapLabel: String = "实时吸附",
    val snapReady: Boolean = false,
) {
    val workflowVisible get() = status == TrackingStatus.AIM || status == TrackingStatus.TOUCH_LIMITED ||
        status == TrackingStatus.GAZE_LIMITED || (status == TrackingStatus.TRACKING_WAIT && draftCount > 0)
}

sealed interface MeasureEvent {
    data object GripPress : MeasureEvent
    data object Options : MeasureEvent
    data object ToggleSnap : MeasureEvent
    data class PickInk(val ink: LineInk) : MeasureEvent
    data class DeleteLine(val ink: LineInk) : MeasureEvent
    data class BindLine(val ink: LineInk) : MeasureEvent
    data class SelectMode(val value: MeasureMode) : MeasureEvent
    data class SelectMethod(val value: InputMethod) : MeasureEvent
    data class SelectUnit(val value: MeasureUnit) : MeasureEvent
    data class SelectPlacement(val value: PanelPlacement) : MeasureEvent
    data class RequestPermission(val value: MeasurePermission) : MeasureEvent
    data class ControlsHover(val inside: Boolean) : MeasureEvent
    data object Add : MeasureEvent
    data object Undo : MeasureEvent
    data object Save : MeasureEvent
    data object OpenHistory : MeasureEvent
    data object OpenPermissions : MeasureEvent
    data object BackToMeasure : MeasureEvent
    data object AskClear : MeasureEvent
    data object ConfirmClear : MeasureEvent
    data object DismissClear : MeasureEvent
    data object UseTouch : MeasureEvent
    data object UseGaze : MeasureEvent
    data object RetryTracking : MeasureEvent
}
