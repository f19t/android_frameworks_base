/*
 * Copyright (C) 2026 f19t
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.ext.volume.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.ext.ui.VerticalSlider
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.res.R

/** 一种响铃方式，[mode] 是 AudioManager 的取值。 */
data class RingerOption(val mode: Int, val icon: Int, val label: Int)

@Immutable class ToolButton(val label: Int, val icon: Int, val onClick: () -> Unit)

/** 一个音量滑块，[value] 从 0 到 1。 */
@Immutable
class VolumeSliderUi(
    val label: String,
    val value: Float,
    val enabled: Boolean,
    /** 两端之间还有几级，见 [VerticalSlider]。 */
    val steps: Int,
    val onChange: (Float) -> Unit,
    val onFinished: (Float) -> Unit,
    val icon: @Composable (Color, Modifier) -> Unit,
)

/**
 * 按音量键时出现在屏幕边上的音量条：响铃方式、滑块、应用音量和更多。
 *
 * 高度不够时（例如横屏）只缩短滑块，按钮保持原大小。
 *
 * @param onTouch 手指在音量条上的每个触摸事件都会调用，用来推迟自动隐藏。
 * @param onTouchBlank 点在各部分之间的空白处。
 * @param floatingSliders 其他正在使用的音量，例如通话时的媒体音量，排在主滑块旁边。
 */
@Composable
fun VolumeBar(
    ringerOptions: List<RingerOption>,
    currentRinger: RingerOption?,
    ringerExpanded: Boolean,
    onRingerClick: (RingerOption) -> Unit,
    slider: VolumeSliderUi?,
    floatingSliders: List<VolumeSliderUi>,
    tools: List<ToolButton>,
    onTouch: () -> Unit,
    onTouchBlank: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnTouch by rememberUpdatedState(onTouch)
    val currentOnTouchBlank by rememberUpdatedState(onTouchBlank)
    Column(
        modifier
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        currentOnTouch()
                    }
                }
            }
            .pointerInput(Unit) { detectTapGestures { currentOnTouchBlank() } },
        spacedBy(GAP),
        Alignment.End,
    ) {
        if (currentRinger != null) {
            RingerButton(ringerOptions, currentRinger, ringerExpanded, onRingerClick)
        }
        Row(
            Modifier.weight(1f, fill = false),
            horizontalArrangement = spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            floatingSliders.forEach { Slider(it, FLOATING_HEIGHT) }
            slider?.let { Slider(it, SLIDER_HEIGHT) }
        }
        if (tools.isNotEmpty()) {
            Column(
                Modifier.clip(SHAPE).background(ExtColors.current.glass).padding(PADDING)
            ) {
                tools.forEach { tool ->
                    CircleButton(tool.icon, stringResource(tool.label), onClick = tool.onClick)
                }
            }
        }
    }
}

/** 平时是一个圆形按钮，点开后横向展开成三个选项。 */
@Composable
private fun RingerButton(
    options: List<RingerOption>,
    current: RingerOption,
    expanded: Boolean,
    onClick: (RingerOption) -> Unit,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    Row(
        Modifier.clip(SHAPE)
            .background(colors.glass)
            .animateContentSize(ExtMotion.open())
            .padding(PADDING)
    ) {
        if (!expanded) {
            CircleButton(
                current.icon,
                stringResource(R.string.ext_volume_ringer, stringResource(current.label)),
                onClick = { onClick(current) },
                onHaptic = { ExtHaptics.segment(view) },
            )
            return@Row
        }
        options.forEach { option ->
            val selected = option.mode == current.mode
            val bg by
                animateColorAsState(
                    if (selected) colors.accent else colors.accent.copy(alpha = 0f),
                    ExtMotion.fade(),
                    label = "ringerBg",
                )
            Box(
                Modifier.extPressScale()
                    .size(BUTTON)
                    .clip(CircleShape)
                    .background(bg)
                    .selectable(selected, role = Role.RadioButton) {
                        ExtHaptics.segment(view)
                        onClick(option)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(option.icon),
                    stringResource(option.label),
                    Modifier.size(ICON),
                    tint = if (selected) Color.White else colors.text,
                )
            }
        }
    }
}

@Composable
private fun CircleButton(
    icon: Int,
    label: String,
    onClick: () -> Unit,
    onHaptic: (() -> Unit)? = null,
) {
    val view = LocalView.current
    Box(
        Modifier.extPressScale()
            .size(BUTTON)
            .clip(CircleShape)
            .clickable(role = Role.Button) {
                if (onHaptic != null) onHaptic() else ExtHaptics.click(view)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), label, Modifier.size(ICON), tint = ExtColors.current.text)
    }
}

@Composable
private fun Slider(slider: VolumeSliderUi, maxHeight: Dp) {
    VerticalSlider(
        value = slider.value,
        label = slider.label,
        onChange = slider.onChange,
        onFinished = slider.onFinished,
        // 勿扰模式下不能调节
        onBlocked = if (slider.enabled) null else NOTHING,
        radius = WIDTH / 2,
        steps = slider.steps,
        modifier =
            Modifier.width(WIDTH).heightIn(max = maxHeight).fillMaxHeight().alpha(if (slider.enabled) 1f else 0.5f),
    ) { tint ->
        slider.icon(tint, Modifier.size(SLIDER_ICON))
    }
}

private val NOTHING = {}
private val WIDTH = 56.dp
private val GAP = 10.dp
private val PADDING = 4.dp
private val BUTTON = 48.dp
private val ICON = 27.dp
private val SLIDER_ICON = 30.dp
private val SLIDER_HEIGHT = 224.dp
private val FLOATING_HEIGHT = 176.dp
private val SHAPE = RoundedCornerShape(28.dp)
