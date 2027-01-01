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

package com.android.systemui.ext.controlcenter.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.ext.pods.Pods
import com.android.systemui.ext.pods.PodsBattery
import com.android.systemui.ext.pods.PodsChannel
import com.android.systemui.ext.pods.PodsMode
import com.android.systemui.ext.pods.PodsPart
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.res.R
import java.text.NumberFormat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** 长按音量展开后，滑块上方的耳机图标、名称和电量。 */
@Composable
internal fun PodsHeader(pods: Pods) {
    val colors = ExtColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            painterResource(R.drawable.ic_ext_pods),
            contentDescription = null,
            Modifier.size(60.dp),
            tint = colors.text,
        )
        Text(
            pods.name,
            Modifier.fixedLine(22.sp),
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style =
                TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
        )
        // 三个部件要放在一行里，字号放得很大时不再跟着变大
        val density = LocalDensity.current
        val lineModifier = Modifier.padding(top = 4.dp).fixedLine(20.sp)
        val limited = Density(density.density, density.fontScale.coerceAtMost(MAX_FONT_SCALE))
        CompositionLocalProvider(LocalDensity provides limited) {
            Row(
                // 还没读到时也占一行，读到后名称不移动
                lineModifier,
                horizontalArrangement = spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (pods.channel == PodsChannel.UNAVAILABLE) {
                    Text(
                        stringResource(R.string.ext_pods_unavailable),
                        color = colors.text,
                        maxLines = 1,
                        style = BATTERY_STYLE,
                    )
                } else {
                    PodsPart.entries.forEach { part ->
                        pods.batteries[part]?.let { BatteryLabel(part, it) }
                    }
                }
            }
        }
    }
}

/** 固定一行的高度。系统会按语言和字体加高文字，不固定的话下面的滑块会跟着移动。 */
@Composable
internal fun Modifier.fixedLine(height: TextUnit): Modifier =
    height(with(LocalDensity.current) { height.toDp() }).wrapContentHeight(unbounded = true)

@Composable
private fun BatteryLabel(part: PodsPart, battery: PodsBattery) {
    val colors = ExtColors.current
    Row(
        Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(part.label), color = colors.text, maxLines = 1, style = BATTERY_STYLE)
        val level = battery.level
        if (level == null) {
            Text(
                stringResource(R.string.ext_pods_disconnected),
                color = colors.text,
                maxLines = 1,
                style = BATTERY_STYLE,
            )
            return@Row
        }
        Text(
            formatPercent(level / 100f),
            color = colors.text,
            maxLines = 1,
            style = BATTERY_STYLE.copy(fontWeight = FontWeight.SemiBold),
        )
        if (battery.isCharging) {
            Icon(
                painterResource(R.drawable.ic_ext_bolt),
                contentDescription = stringResource(R.string.ext_island_charging),
                Modifier.size(14.dp),
                tint = colors.text,
            )
        } else if (battery.isLow) {
            Text(
                stringResource(R.string.ext_pods_low),
                color = colors.text,
                maxLines = 1,
                style = BATTERY_STYLE,
            )
        }
    }
}

/**
 * 聆听模式的选择条：通透、自适应、降噪。选中自适应时中间一格变宽，左右拖动调强度。
 *
 * @param open 展开程度，从 0 到 1。从第一个圆形按钮的位置向两边展开。
 * @param strength 自适应强度，从 0 到 1，越靠近降噪一侧越大
 */
@Composable
internal fun ListeningModes(
    selected: PodsMode?,
    strength: Float,
    open: () -> Float,
    onSelect: (PodsMode) -> Unit,
    onStrength: (Float) -> Unit,
) {
    val colors = ExtColors.current
    val spread by
        animateFloatAsState(
            if (selected == PodsMode.ADAPTIVE) ADAPTIVE_WEIGHT else 1f,
            ExtMotion.control(),
            label = "listening_modes",
        )
    // 左右表示降噪从小到大，从右到左的语言里也不翻转
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(Modifier.widthIn(max = BAR_WIDTH).blockTaps()) {
            val unit = (maxWidth - BAR_PADDING * 2) / (2f + spread)
            val collapsedStart = (maxWidth - OPTION_ROW_INNER) / 2
            fun widthOf(mode: PodsMode) = if (mode == PodsMode.ADAPTIVE) unit * spread else unit
            Column(Modifier.fillMaxWidth(), verticalArrangement = spacedBy(4.dp)) {
                Row(
                    Modifier.fillMaxWidth()
                        .height(ControlCenterDimens.TileCircle)
                        .graphicsLayer {
                            alpha = (open() * 4f).coerceIn(0f, 1f)
                            shape = RevealShape(open().coerceIn(0f, 1f), collapsedStart)
                            clip = true
                        }
                        .background(colors.glass)
                        .padding(BAR_PADDING)
                        .selectableGroup()
                ) {
                    PodsMode.Choices.forEach { mode ->
                        if (mode == PodsMode.ADAPTIVE) {
                            AdaptiveSegment(
                                selected = selected == mode,
                                width = widthOf(mode),
                                strength = strength,
                                onSelect = { onSelect(mode) },
                                onStrength = onStrength,
                            )
                        } else {
                            Segment(mode, selected == mode, widthOf(mode)) { onSelect(mode) }
                        }
                    }
                }
                Row(
                    Modifier.padding(horizontal = BAR_PADDING)
                        .graphicsLayer { alpha = ((open() - 0.4f) / 0.6f).coerceIn(0f, 1f) }
                        // 图标已经带了名称，不重复朗读
                        .clearAndSetSemantics {}
                ) {
                    PodsMode.Choices.forEach { mode ->
                        Text(
                            stringResource(mode.label),
                            Modifier.width(widthOf(mode)),
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            style =
                                TextStyle(
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Segment(mode: PodsMode, selected: Boolean, width: Dp, onSelect: () -> Unit) {
    val colors = ExtColors.current
    val view = LocalView.current
    val background by
        animateColorAsState(
            if (selected) colors.accent else colors.accent.copy(alpha = 0f),
            ExtMotion.fade(),
            label = "listening_mode",
        )
    Box(
        Modifier.width(width)
            .fillMaxHeight()
            .clip(CircleShape)
            .background(background)
            .selectable(selected, role = Role.RadioButton) {
                if (!selected) {
                    ExtHaptics.segment(view)
                    onSelect()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        ModeIcon(mode, selected)
    }
}

@Composable
private fun AdaptiveSegment(
    selected: Boolean,
    width: Dp,
    strength: Float,
    onSelect: () -> Unit,
    onStrength: (Float) -> Unit,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val density = LocalDensity.current
    var dragging by remember { mutableStateOf(false) }
    var shown by remember { mutableFloatStateOf(strength) }
    val currentWidth by rememberUpdatedState(width)
    val currentOnStrength by rememberUpdatedState(onStrength)

    // 松手后稍等再跟随耳机报告的值，免得先弹回旧的位置
    LaunchedEffect(strength, dragging) {
        if (dragging) return@LaunchedEffect
        delay(SETTLE_MS)
        shown = strength
    }
    // 拖动中停顿一下才发送，不会一路发很多次
    LaunchedEffect(shown, dragging) {
        if (!dragging) return@LaunchedEffect
        delay(SEND_DELAY_MS)
        currentOnStrength(shown)
    }

    val position by
        animateFloatAsState(
            if (selected) shown else 0.5f,
            if (dragging) snap() else ExtMotion.control(),
            label = "adaptive_strength",
        )
    val background by
        animateColorAsState(
            if (selected) colors.glassPressed else colors.glassPressed.copy(alpha = 0f),
            ExtMotion.fade(),
            label = "adaptive_background",
        )
    val thumb by
        animateColorAsState(
            if (selected) colors.accent else colors.accent.copy(alpha = 0f),
            ExtMotion.fade(),
            label = "adaptive_thumb",
        )
    val rings by
        animateFloatAsState(if (selected) RING_ALPHA else 0f, ExtMotion.fade(), label = "rings")
    val strengthLabel = stringResource(R.string.ext_pods_strength)

    Box(
        Modifier.width(width)
            .fillMaxHeight()
            .clip(CircleShape)
            .background(background)
            .selectable(selected, role = Role.RadioButton) {
                if (!selected) {
                    ExtHaptics.segment(view)
                    onSelect()
                }
            }
            .draggable(
                rememberDraggableState { delta ->
                    val range = with(density) { (currentWidth - THUMB_WIDTH).toPx() }
                    if (range <= 0f) return@rememberDraggableState
                    val old = shown
                    shown = (old + delta / range).coerceIn(0f, 1f)
                    if (shown != old && (shown == 0f || shown == 1f)) ExtHaptics.sliderEdge(view)
                },
                Orientation.Horizontal,
                enabled = selected,
                onDragStarted = { dragging = true },
                onDragStopped = {
                    currentOnStrength(shown)
                    dragging = false
                },
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Ring(Alignment.CenterStart, rings)
        Ring(Alignment.CenterEnd, rings)
        Box(
            Modifier.offset {
                    val range = (width - THUMB_WIDTH).coerceAtLeast(0.dp).toPx()
                    IntOffset((range * position).roundToInt(), 0)
                }
                .width(THUMB_WIDTH)
                .fillMaxHeight()
                .background(thumb, CircleShape)
                .then(
                    if (selected) {
                        Modifier.semantics {
                            contentDescription = strengthLabel
                            progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                            setProgress { target ->
                                shown = target.coerceIn(0f, 1f)
                                currentOnStrength(shown)
                                true
                            }
                        }
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            ModeIcon(PodsMode.ADAPTIVE, selected)
        }
    }
}

/** 标出拖动范围的圆环，圆心与滑块停在两端时的中心重合。 */
@Composable
private fun Ring(alignment: Alignment, alpha: Float) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = (THUMB_WIDTH - RING_SIZE) / 2).alpha(alpha),
        contentAlignment = alignment,
    ) {
        Box(Modifier.size(RING_SIZE).border(2.dp, ExtColors.current.text, CircleShape))
    }
}

@Composable
private fun ModeIcon(mode: PodsMode, selected: Boolean) {
    Icon(
        painterResource(mode.icon),
        contentDescription = stringResource(mode.label),
        Modifier.size(ControlCenterDimens.TileIcon),
        tint = if (selected) Color.White else ExtColors.current.text,
    )
}

/** 从第一个圆形按钮的大小和位置展开到整条。 */
private class RevealShape(private val open: Float, private val collapsedStart: Dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val start = with(density) { collapsedStart.toPx() }.coerceAtLeast(0f)
        val left = start * (1f - open)
        val collapsedRight = (start + size.height).coerceAtMost(size.width)
        val right = collapsedRight + (size.width - collapsedRight) * open
        return Outline.Rounded(
            RoundRect(left, 0f, right, size.height, CornerRadius(size.height / 2f))
        )
    }
}

internal fun formatPercent(value: Float): String = NumberFormat.getPercentInstance().format(value)

private val BATTERY_STYLE =
    TextStyle(fontSize = 13.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
private const val MAX_FONT_SCALE = 1.3f
private val BAR_WIDTH = 326.dp
private val BAR_PADDING = 4.dp
/** 三个圆形按钮从第一个的左边到最后一个的右边。 */
private val OPTION_ROW_INNER =
    EXPANDED_OPTION_WIDTH * 2 + ControlCenterDimens.Gap * 2 + ControlCenterDimens.TileCircle
private val THUMB_WIDTH = 68.dp
private val RING_SIZE = 14.dp
private const val RING_ALPHA = 0.45f
private const val ADAPTIVE_WEIGHT = 2.3f
private const val SETTLE_MS = 300L
private const val SEND_DELAY_MS = 150L
