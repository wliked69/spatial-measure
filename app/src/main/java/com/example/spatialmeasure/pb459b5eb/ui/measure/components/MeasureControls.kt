package com.example.spatialmeasure.pb459b5eb.ui.measure.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.res.painterResource
import com.example.spatialmeasure.pb459b5eb.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spatialmeasure.pb459b5eb.content.RulerPalette
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import com.example.spatialmeasure.pb459b5eb.ui.measure.*
import com.pico.spatial.ui.design.*
import com.pico.spatial.ui.design.windows.AlertDialog

private val light = Color(RulerPalette.Light)
private val muted = Color(RulerPalette.Muted)
private val night = Color(RulerPalette.Night)
private val surface = Color(RulerPalette.Surface)
private fun colorOf(ink: LineInk) = Color(RulerPalette.line(ink))

@Composable
private fun Action(
    title: String, event: MeasureEvent, send: (MeasureEvent) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, accent: Color? = null,
) {
    val danger = event == MeasureEvent.ConfirmClear
    Button(modifier = modifier.height(54.dp), enabled = enabled, onClick = { send(event) },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (danger) Color(RulerPalette.Dangerous) else accent ?: surface,
            contentColor = if (accent != null) night else light,
        )) {
        Text(title, style = PicoTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun Caption(value: String, color: Color = muted) {
    Text(value, color = color, style = PicoTheme.typography.bodyMedium.copy(
        fontSize = 17.sp, lineHeight = 24.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Heading(value: String) {
    Text(value, color = light, style = PicoTheme.typography.titleLarge.copy(
        fontSize = 25.sp, fontWeight = FontWeight.Bold), maxLines = 1)
}

@Composable
private fun <T> Choices(
    options: List<T>, selected: T, enabled: (T) -> Boolean = { true },
    title: (T) -> String, choose: (T) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { item ->
            ToggleButton(checked = item == selected, onCheckedChange = { if (it) choose(item) },
                enabled = enabled(item), modifier = Modifier.weight(1f).height(54.dp),
                colors = ToggleButtonDefaults.toggleButtonColors(
                    checkedContainerColor = light, checkedContentColor = night,
                    uncheckedContainerColor = surface, uncheckedContentColor = light)) {
                Text(title(item), style = PicoTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

@Composable
private fun Options(state: MeasureUiState, send: (MeasureEvent) -> Unit) {
    val settings = state.settings
    Choices(MeasureMode.entries, settings.mode, title = { it.modeLabel }) { send(MeasureEvent.SelectMode(it)) }
    Choices(InputMethod.entries, settings.method,
        enabled = { it == InputMethod.TOUCH || state.rayEnabled },
        title = { if (it == InputMethod.RAY) "射线贴面" else "指尖直触" }) {
        send(MeasureEvent.SelectMethod(it))
    }
    Choices(MeasureUnit.entries, settings.unit, title = { it.symbol }) { send(MeasureEvent.SelectUnit(it)) }
    Choices(PanelPlacement.entries, settings.placement,
        title = { if (it == PanelPlacement.FIXED) "固定面板" else "跟随左手" }) {
        send(MeasureEvent.SelectPlacement(it))
    }
    Action("追踪与权限", MeasureEvent.OpenPermissions, send, Modifier.fillMaxWidth())
    Caption("看着端点捏住可拖动；捏住不动可锁定或解锁。实时吸附仅使用本机深度图。")
}

@Composable
private fun InkChoices(state: MeasureUiState, send: (MeasureEvent) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Caption(state.nextInk?.let { "下一条  ·  " + it.title } ?: "颜色已用完", light)
        Spacer(Modifier.weight(1f))
        Caption(when {
            state.alignedTargets.isNotEmpty() -> "已对准 · 请移动"
            state.following.isNotEmpty() -> "跟随中 · " + state.following.size
            state.recovering.isNotEmpty() -> "正在找回"
            state.attached.isNotEmpty() -> "跟随暂停"
            state.lines.isEmpty() -> "点选线色"
            else -> "数字为已用线色"
        })
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        LineInk.entries.forEach { ink ->
            val used = state.lines.indexOfFirst { it.ink == ink }
            val selected = ink == state.nextInk
            val text = when {
                used >= 0 -> (used + 1).toString()
                selected -> "✓"
                else -> ""
            }
            val description = ink.title + when {
                used >= 0 -> "，第 ${used + 1} 条，查看记录"
                selected -> "，当前选中"
                else -> "，设为下一条线色"
            }
            IconButton(
                modifier = Modifier.size(46.dp).semantics { contentDescription = description },
                size = IconButtonDefaults.Small,
                colors = IconButtonDefaults.iconButtonColors(containerColor = colorOf(ink), contentColor = night),
                onClick = { send(if (used >= 0) MeasureEvent.OpenHistory else MeasureEvent.PickInk(ink)) },
            ) {
                Text(text, style = PicoTheme.typography.titleMedium.copy(
                    fontSize = 21.sp, fontWeight = FontWeight.Bold), maxLines = 1)
            }
        }
    }
}

@Composable
private fun MeasureWorkflow(state: MeasureUiState, send: (MeasureEvent) -> Unit) {
    val direct = state.settings.mode == MeasureMode.DISTANCE
    val accent = colorOf(state.nextInk ?: LineInk.MINT)
    Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.CenterStart) {
        Caption(state.contextGuide)
    }
    if (direct) InkChoices(state, send)
    else {
        Caption(state.settings.mode.modeLabel + "  ·  " + if (state.completedPointCount > 0)
            "已完成 " + state.completedPointCount + " 点" else "${state.draftCount} 点")
        Heading(state.readout.value)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Action("撤回", MeasureEvent.Undo, send, Modifier.weight(1f), state.canUndo, light)
        when {
            state.status == TrackingStatus.HAND_BLOCKED ->
                Action("手追权限", MeasureEvent.OpenPermissions, send, Modifier.weight(1.2f), accent = accent)
            !state.eyeGranted ->
                Action("允许眼动", MeasureEvent.RequestPermission(MeasurePermission.EYE_TRACKING), send,
                    Modifier.weight(1.2f), !state.permissionBusy, accent)
            state.effectiveMethod == InputMethod.RAY ->
                Action("改用直触", MeasureEvent.SelectMethod(InputMethod.TOUCH), send, Modifier.weight(1.2f))
            else -> Action(state.snapLabel, MeasureEvent.ToggleSnap, send, Modifier.weight(1.2f),
                !state.permissionBusy, if (state.snapReady) colorOf(LineInk.MINT) else null)
        }
        when {
            direct -> Action("记录", MeasureEvent.OpenHistory, send, Modifier.weight(1f))
            else -> Action("完成", MeasureEvent.Save, send, Modifier.weight(1f), state.canSave, accent)
        }
    }
}

@Composable
private fun HistoryPanel(state: MeasureUiState, send: (MeasureEvent) -> Unit) {
    if (state.lines.isEmpty() && state.history.isEmpty()) Caption("捏住拉线，松开后线段自动保留在这里。")
    Caption(state.historyNotice ?: "让线经过盒子。点「贴物」后移开手，看向盒子。锁定点保持原位。")
    state.lines.forEachIndexed { index, line ->
        val attached = line.ink in state.attached
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(15.dp).background(colorOf(line.ink), CircleShape))
            Column(Modifier.weight(1f)) {
                Caption("${index + 1}   " + line.text, light)
                if (attached) Caption(when (line.ink) {
                    in state.alignedTargets -> "已对准 · 请移动"
                    in state.following -> "跟随中"
                    in state.recovering -> "正在找回"
                    else -> "脱离后重贴"
                })
            }
            Action(if (attached) "脱离" else if (state.bindingInk == line.ink) "取消" else "贴物",
                MeasureEvent.BindLine(line.ink), send, enabled = state.bindingInk == null || state.bindingInk == line.ink,
                accent = if (attached) colorOf(line.ink) else null)
            Action("移除", MeasureEvent.DeleteLine(line.ink), send)
        }
    }
    if (state.history.isNotEmpty()) Caption("已存读数")
    state.history.forEach { record -> Caption(record.label + "    " + record.value, light) }
    Action("清空全部", MeasureEvent.AskClear, send, Modifier.fillMaxWidth(), state.canClear)
}

@Composable
private fun PermissionsPanel(state: MeasureUiState, send: (MeasureEvent) -> Unit) {
    Caption(state.permissionSummary)
    Caption("测量需手追和眼动。可选实时吸附须允许相机与空间数据，仅读取深度，不存图。")
    Action("检查眼动追踪", MeasureEvent.RequestPermission(MeasurePermission.EYE_TRACKING), send,
        Modifier.fillMaxWidth(), !state.permissionBusy)
    Action("检查手部追踪", MeasureEvent.RequestPermission(MeasurePermission.HAND_TRACKING), send,
        Modifier.fillMaxWidth(), !state.permissionBusy)
    Action("授权实时深度", MeasureEvent.RequestPermission(MeasurePermission.LIVE_DEPTH), send,
        Modifier.fillMaxWidth(), !state.permissionBusy)
    Action("重新检查追踪", MeasureEvent.RetryTracking, send, Modifier.fillMaxWidth(), !state.permissionBusy)
}

@Composable
private fun ClearDialog(send: (MeasureEvent) -> Unit) {
    val cancel = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = { send(MeasureEvent.DismissClear) },
        title = { Text("移除所有线段、草稿和记录？清空后不能撤回。") },
        buttons = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("取消", MeasureEvent.DismissClear, send, Modifier.fillMaxWidth().focusRequester(cancel))
                Action("确认清空", MeasureEvent.ConfirmClear, send, Modifier.fillMaxWidth())
            }
            LaunchedEffect(cancel) { cancel.requestFocus() }
        },
    )
}

@Composable
internal fun MeasureControls(
    state: MeasureUiState, send: (MeasureEvent) -> Unit, dragPanel: (Vec3) -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        InstrumentPanel(state, send)
        if (state.panelPinned && !state.showClearDialog) PanelGrip(state, send, dragPanel)
    }
}

/** AttachmentPanels have no system chrome. A separate large hit target uses the SDK spatial
 * drag gesture; never reinterpret drags over buttons or the record list as panel movement. */
@Composable
private fun PanelGrip(state: MeasureUiState, send: (MeasureEvent) -> Unit, dragPanel: (Vec3) -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val physical = LocalPhysicalLengthConverter.current
    var targeted by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    Box(Modifier.size(144.dp, 120.dp).semantics { contentDescription = "捏住空间标尺图标拖动面板，松开固定" }
        .pointerInput(Unit) {
            try {
                awaitPointerEventScope {
                    while (true) {
                        val type = awaitPointerEvent(PointerEventPass.Initial).type
                        when (type) {
                            PointerEventType.Enter, PointerEventType.Press -> {
                                targeted = true
                                if (type == PointerEventType.Press) send(MeasureEvent.GripPress)
                                send(MeasureEvent.ControlsHover(true))
                            }
                            PointerEventType.Exit, PointerEventType.Release -> {
                                targeted = false
                                if (!dragging) send(MeasureEvent.ControlsHover(false))
                            }
                        }
                    }
                }
            } finally { send(MeasureEvent.ControlsHover(false)) }
        }
        .pointerInput(context, density, physical) {
            fun end() {
                dragging = false
                send(MeasureEvent.ControlsHover(false))
            }
            detectSpatialDragGesture(context,
                onDragStart = { _, _ -> dragging = true; send(MeasureEvent.GripPress); send(MeasureEvent.ControlsHover(true)) },
                onDragCancel = { _ -> end() }, onDragEnd = { _ -> end() },
            ) { gesture ->
                fun metres(pixels: Float) = with(density) {
                    physical.dpToLength(pixels.toDp(), LengthUnit.Meters)
                }
                val d = gesture.dragAmount
                dragPanel(Vec3(metres(d.x), -metres(d.y), metres(d.z)))
            }
        }, contentAlignment = Alignment.Center) {
        val grabbed = dragging || state.gripHeld
        val active = grabbed || targeted || state.gripFocused
        Box(Modifier.size(if (grabbed) 106.dp else if (active) 96.dp else 81.dp)
            .background(if (grabbed) colorOf(LineInk.MINT) else if (active) light else night, CircleShape)
            .padding(if (active) 4.dp else 2.dp)) {
            Image(painter = painterResource(R.mipmap.ic_ruler_depth), contentDescription = null,
                modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun InstrumentPanel(state: MeasureUiState, send: (MeasureEvent) -> Unit) {
    val main = state.page == MeasurePage.MEASURE
    val title = when (state.page) {
        MeasurePage.MEASURE -> "空间标尺"
        MeasurePage.OPTIONS -> "测量设置"
        MeasurePage.HISTORY -> "测量记录"
        MeasurePage.PERMISSIONS -> "追踪与权限"
    }
    // Mixed Stage attachments have no window glass. A compact, opaque instrument
    // face maintains contrast on both light and dark passthrough scenes.
    Column(Modifier.width(480.dp).height(if (main) 314.dp else 478.dp)
        .background(Color(RulerPalette.Panel), RoundedCornerShape(32.dp))
        .pointerInput(Unit) {
            try {
                awaitPointerEventScope {
                    while (true) {
                        when (awaitPointerEvent(PointerEventPass.Initial).type) {
                            PointerEventType.Enter, PointerEventType.Press -> send(MeasureEvent.ControlsHover(true))
                            PointerEventType.Release, PointerEventType.Exit -> send(MeasureEvent.ControlsHover(false))
                        }
                    }
                }
            } finally { send(MeasureEvent.ControlsHover(false)) }
        }.padding(horizontal = 22.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Heading(title)
            if (main) Caption(if (state.panelPinned) "捏住图标拖动"
                else "${state.lines.size} / ${LineInk.entries.size}   ·   ${state.settings.unit.symbol}")
            Spacer(Modifier.weight(1f))
            if (main) Action("设置", MeasureEvent.Options, send)
            else Action("返回", MeasureEvent.BackToMeasure, send, enabled = !state.permissionBusy, accent = light)
        }
        key(state.page) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (state.page) {
                    MeasurePage.MEASURE -> MeasureWorkflow(state, send)
                    MeasurePage.OPTIONS -> Options(state, send)
                    MeasurePage.HISTORY -> HistoryPanel(state, send)
                    MeasurePage.PERMISSIONS -> PermissionsPanel(state, send)
                }
            }
        }
        if (state.showClearDialog) ClearDialog(send)
    }
}

@Composable
internal fun WorldReadout(ink: LineInk, label: DimensionLabel?) {
    // Stable dimensions keep the attachment centered as the value crosses digit boundaries.
    Box(Modifier.size(210.dp, 58.dp), contentAlignment = Alignment.Center) {
        if (label != null) {
            Box(Modifier.background(night, RoundedCornerShape(24.dp)).padding(horizontal = 15.dp, vertical = 6.dp)) {
                Text(label.text, color = colorOf(ink), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = PicoTheme.typography.titleLarge.copy(
                        fontSize = if (label.text.length <= 8) 29.sp else 23.sp,
                        lineHeight = 36.sp, fontWeight = FontWeight.Bold))
            }
        }
    }
}
