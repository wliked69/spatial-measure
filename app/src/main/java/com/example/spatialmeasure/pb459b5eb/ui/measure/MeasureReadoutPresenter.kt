package com.example.spatialmeasure.pb459b5eb.ui.measure

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import com.example.spatialmeasure.pb459b5eb.domain.usecase.MeasurementCalculatorUseCase

internal val MeasureMode.modeLabel: String get() = when (this) {
    MeasureMode.DISTANCE -> "两点直距"
    MeasureMode.POLYLINE -> "多段折线"
    MeasureMode.AREA -> "闭合面积"
}

internal val MeasureMode.metricLabel: String get() = when (this) {
    MeasureMode.DISTANCE -> "空间直距"
    MeasureMode.POLYLINE -> "折线总长"
    MeasureMode.AREA -> "平面面积"
}

internal class MeasureReadoutPresenter(private val calculator: MeasurementCalculatorUseCase) {
    fun format(readout: MeasureReadout, unit: MeasureUnit): Pair<String, String> = when (readout) {
        is MeasureReadout.Distance -> calculator.length(readout.metres, unit) to
            ("水平 ΔXZ " + calculator.length(readout.horizontalM, unit) +
                "　垂直 ΔY " + calculator.length(readout.verticalM, unit, signed = true))
        is MeasureReadout.Polyline -> calculator.length(readout.totalM, unit) to
            readout.segmentsM.mapIndexed { i, length -> "第 " + (i + 1) + " 段 " + calculator.length(length, unit) }
                .joinToString("　")
        is MeasureReadout.Area -> calculator.area(readout.squareMetres, unit) to
            ("周长 " + calculator.length(readout.perimeterM, unit) +
                if (unit == MeasureUnit.M) "" else "　基准 " + calculator.area(readout.squareMetres, MeasureUnit.M))
    }

    fun issueText(issue: MeasurementIssue?, mode: MeasureMode) = when (issue) {
        MeasurementIssue.INVALID_POINT -> "位置无效，请调整输入。"
        MeasurementIssue.DUPLICATE -> "该位置已有测点，请换一个点。"
        MeasurementIssue.NON_PLANAR -> "测点偏离平面 · 请把偏出的点拖回，或撤回重画"
        MeasurementIssue.SELF_INTERSECTION -> "边线交叉 · 请顺着边界加点，或拖动拐点"
        MeasurementIssue.DEGENERATE -> "点太接近直线 · 请把拐点向外拖"
        MeasurementIssue.TOO_FEW_POINTS -> if (mode == MeasureMode.AREA) "至少需要三个有效点。" else "至少需要两个有效点。"
        null -> ""
    }

    fun context(status: TrackingStatus): Pair<String, String> = when (status) {
        TrackingStatus.AIM -> "追踪就绪" to "看着圆环捏合确认。"
        TrackingStatus.TOUCH_LIMITED -> "有限测量 · 仅直触" to "深度未就绪，指尖仍可自由定位。"
        TrackingStatus.GAZE_LIMITED -> "有限测量 · 头显准星" to "请转头瞄准已识别表面；有候选时可用面板打点。"
        TrackingStatus.SPACE_BLOCKED -> "需要实时深度权限" to "贴面已暂停。可授权，或改用有效的右手直触。"
        TrackingStatus.HAND_BLOCKED -> "需要手部追踪权限" to "选择「追踪与权限 → 检查手部追踪」并允许。指尖直触不需要实时深度。"
        TrackingStatus.TRACKING_WAIT -> "等待手部追踪" to "抬起右手，张开拇指和食指。看不到圆环时，请检查系统手部追踪。"
    }

    fun permission(state: PermissionState) = when (state) {
        PermissionState.UNKNOWN -> "待检查"
        PermissionState.GRANTED -> "已允许"
        PermissionState.DENIED -> "未允许"
    }
}
