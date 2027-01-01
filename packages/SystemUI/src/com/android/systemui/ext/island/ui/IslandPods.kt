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

package com.android.systemui.ext.island.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.ext.controlcenter.ui.formatPercent
import com.android.systemui.ext.island.IslandColors
import com.android.systemui.ext.island.IslandItem
import com.android.systemui.ext.island.IslandPods
import com.android.systemui.ext.pods.PodsBattery
import com.android.systemui.ext.pods.PodsMode
import com.android.systemui.ext.pods.PodsPart
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.res.R
import java.text.NumberFormat
import kotlin.math.roundToInt

/** AirPods 的卡片：名称和状态在摄像头开孔两侧，下面是三个电量环和聆听模式。 */
@Composable
internal fun PodsCard(item: IslandItem, pods: IslandPods, cutout: CardCutout?) {
    Column(Modifier.fillMaxWidth().padding(start = Inset, end = Inset, bottom = Inset)) {
        Header(item.title, item.subtitle.orEmpty(), cutout)
        if (pods.batteries.isNotEmpty()) Batteries(pods.batteries)
        if (pods.onSelectMode != null) {
            ModeBar(
                pods.mode,
                pods.onSelectMode,
                Modifier.padding(top = if (pods.batteries.isEmpty()) 8.dp else 16.dp),
            )
        }
        if (pods.batteries.isEmpty() && pods.onSelectMode == null) {
            Text(
                stringResource(R.string.ext_pods_no_data),
                Modifier.padding(start = 11.dp, top = 8.dp, end = 11.dp, bottom = 11.dp),
                style = NoteStyle.copy(fontSize = 14.sp, lineHeight = 20.sp),
            )
        }
    }
}

@Composable
private fun Header(title: String, note: String, cutout: CardCutout?) {
    Row(
        // 与开孔上下对齐，所以行高是开孔中心到卡片顶部的两倍
        Modifier.fillMaxWidth()
            .heightIn(min = maxOf(HeaderHeight, (cutout?.centerY ?: 0.dp) * 2))
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            Modifier.weight(1f),
            style = NameStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(cutout?.gap ?: 12.dp))
        Box(
            if (cutout != null) Modifier.weight(1f) else Modifier,
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(note, style = NoteStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Batteries(batteries: Map<PodsPart, PodsBattery>) {
    // 左耳在左，从右到左的语言里也不翻转
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxWidth().padding(start = 11.dp, top = 10.dp, end = 11.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            PodsPart.entries.forEach { part ->
                batteries[part]?.let { Battery(part, it, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Battery(part: PodsPart, battery: PodsBattery, modifier: Modifier) {
    val value =
        battery.level?.let { formatPercent(it / 100f) }
            ?: stringResource(R.string.ext_pods_disconnected)
    val description =
        listOfNotNull(
                stringResource(part.label),
                value,
                if (battery.isCharging) stringResource(R.string.ext_island_charging) else null,
            )
            .joinToString("，")
    Column(
        modifier.clearAndSetSemantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(RingSize).drawBehind { drawRing(battery, RingStroke, showBolt = true) },
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painterResource(
                    if (part == PodsPart.CASE) R.drawable.ic_ext_pods_case
                    else R.drawable.ic_ext_pods_bud
                ),
                contentDescription = null,
                modifier =
                    Modifier.size(46.dp)
                        // 图里画的是左耳，右耳是它的镜像
                        .scale(scaleX = if (part == PodsPart.RIGHT) -1f else 1f, scaleY = 1f)
                        .alpha(if (battery.level == null) 0.35f else 1f),
            )
        }
        // 高度固定，“未连接”的字号小一些也不会让几列高低不一
        Box(
            Modifier.padding(top = 7.dp)
                .height(with(LocalDensity.current) { ValueStyle.lineHeight.toDp() }),
            contentAlignment = Alignment.Center,
        ) {
            if (battery.level == null) {
                Text(
                    value,
                    style = NoteStyle.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                val color = if (battery.isLow) IslandColors.Red else IslandColors.Text
                val unit = if (battery.isLow) IslandColors.Red else IslandColors.TextSecondary
                Text(percentText(value, unit), style = ValueStyle.copy(color = color), maxLines = 1)
            }
        }
    }
}

/** 百分号缩小变淡，数字更突出。有的语言百分号在前面，按字符判断。 */
private fun percentText(value: String, unit: Color) = buildAnnotatedString {
    value.forEach { c ->
        if (c.isDigit()) {
            append(c)
        } else {
            withStyle(SpanStyle(unit, fontSize = 11.sp, fontWeight = FontWeight.Medium)) {
                append(c)
            }
        }
    }
}

/** 底环用同色的淡色。充电时闪电压在圆环顶上，不占数字的位置。 */
private fun DrawScope.drawRing(battery: PodsBattery, width: Dp, showBolt: Boolean) {
    val color =
        when {
            battery.level == null -> IslandColors.TextSecondary
            battery.isLow -> IslandColors.Red
            else -> IslandColors.Green
        }
    val stroke = Stroke(width.toPx(), cap = StrokeCap.Round)
    val topLeft = Offset(stroke.width / 2, stroke.width / 2)
    val arc = Size(size.width - stroke.width, size.height - stroke.width)
    drawArc(color.copy(alpha = 0.2f), 0f, 360f, false, topLeft, arc, style = stroke)
    val level = battery.level ?: return
    if (level > 0) drawArc(color, -90f, 3.6f * level, false, topLeft, arc, style = stroke)
    if (!showBolt || !battery.isCharging) return

    val bolt =
        Path().apply {
            fun x(value: Float) = center.x + value.dp.toPx()
            fun y(value: Float) = stroke.width / 2 + value.dp.toPx()
            moveTo(x(1.3f), y(-7.5f))
            lineTo(x(-4.6f), y(1.1f))
            lineTo(x(-0.7f), y(1.1f))
            lineTo(x(-1.3f), y(7.5f))
            lineTo(x(4.6f), y(-1.1f))
            lineTo(x(0.7f), y(-1.1f))
            close()
        }
    // 先用底色描一圈，把圆环断开
    drawPath(bolt, IslandColors.Surface, style = Stroke(5.dp.toPx(), join = StrokeJoin.Round))
    drawPath(bolt, color)
}

/** 聆听模式。选中的一格变宽并显示名称，滑块跟着移过去。 */
@Composable
private fun ModeBar(selected: PodsMode?, onSelect: (PodsMode) -> Unit, modifier: Modifier) {
    val view = LocalView.current
    // 左右表示降噪从小到大，从右到左的语言里也不翻转
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(
            modifier
                .fillMaxWidth()
                .height(BarHeight)
                .background(IslandColors.Segments, CircleShape)
                .padding(horizontal = BarPadding)
                .selectableGroup()
        ) {
            val shares =
                PodsMode.Choices.map { mode ->
                    val share by
                        animateFloatAsState(
                            if (mode == selected) 1f else 0f,
                            ExtMotion.control(),
                            label = "mode",
                        )
                    share
                }
            val total = shares.sum()
            val unit = maxWidth / (shares.size + SELECTED_EXTRA * total)
            val widths = shares.map { unit * (1f + SELECTED_EXTRA * it) }
            val starts = widths.runningFold(0.dp) { start, width -> start + width }
            if (total > 0.01f) {
                var x = 0.dp
                var width = 0.dp
                shares.forEachIndexed { i, share ->
                    x += starts[i] * (share / total)
                    width += widths[i] * (share / total)
                }
                Box(
                    Modifier.offset(x, BarPadding)
                        .size(width, BarHeight - BarPadding * 2)
                        .alpha(total.coerceIn(0f, 1f))
                        .background(IslandColors.SegmentSelected, CircleShape)
                        .border(1.dp, ThumbEdge, CircleShape)
                )
            }
            // 名称按选中后的宽度排版，变宽的过程中不会先被截断
            val labelWidth =
                maxWidth * ((1f + SELECTED_EXTRA) / (shares.size + SELECTED_EXTRA)) -
                    ModeIconSize - LabelGap - 16.dp
            Row(Modifier.fillMaxHeight()) {
                PodsMode.Choices.forEachIndexed { i, mode ->
                    ModeSegment(mode, mode == selected, shares[i], widths[i], labelWidth) {
                        if (mode != selected) {
                            ExtHaptics.segment(view)
                            onSelect(mode)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeSegment(
    mode: PodsMode,
    selected: Boolean,
    share: Float,
    width: Dp,
    labelWidth: Dp,
    onClick: () -> Unit,
) {
    val label = stringResource(mode.label)
    val shown = share.coerceIn(0f, 1f)
    Row(
        Modifier.width(width)
            .fillMaxHeight()
            .extPressScale()
            .selectable(
                selected,
                remember { MutableInteractionSource() },
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            painterResource(mode.icon),
            contentDescription = label,
            tint = lerp(IslandColors.TextSecondary, IslandColors.Blue, shown),
            modifier = Modifier.size(ModeIconSize),
        )
        Text(
            label,
            Modifier.clearAndSetSemantics {}
                .alpha(shown)
                .layout { measurable, _ ->
                    val text =
                        measurable.measure(
                            Constraints(maxWidth = labelWidth.roundToPx().coerceAtLeast(0))
                        )
                    val gap = LabelGap.roundToPx()
                    layout(((text.width + gap) * shown).roundToInt(), text.height) {
                        text.place(gap, 0)
                    }
                },
            style = ModeStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 胶囊左侧并排的两只耳机，耳塞朝外。 */
@Composable
internal fun PodsPair() {
    Box(Modifier.size(PairWidth, PairHeight)) {
        val bud = painterResource(R.drawable.ic_ext_pods_bud)
        Image(
            bud,
            contentDescription = null,
            modifier =
                Modifier.align(Alignment.CenterStart)
                    .offset(x = -PairShift)
                    .requiredSize(PairBud)
                    .scale(scaleX = -1f, scaleY = 1f),
        )
        Image(
            bud,
            contentDescription = null,
            modifier =
                Modifier.align(Alignment.CenterEnd)
                    .offset(x = PairShift)
                    .requiredSize(PairBud),
        )
    }
}

/** 胶囊右侧的电量环。 */
@Composable
internal fun PodsPillBattery(battery: PodsBattery) {
    val level = battery.level ?: return
    Box(
        Modifier.size(PillRingSize)
            .drawBehind { drawRing(battery, PillRingStroke, showBolt = false) }
            .clearAndSetSemantics { contentDescription = formatPercent(level / 100f) },
        contentAlignment = Alignment.Center,
    ) {
        // 圆环大小固定，数字不跟随系统字号放大
        val fontSize = with(LocalDensity.current) { 10.5.dp.toSp() }
        Text(
            NumberFormat.getIntegerInstance().format(level),
            style = ValueStyle.copy(fontSize = fontSize, lineHeight = fontSize),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 选择条离卡片边缘的距离，圆角与卡片同心。 */
private val Inset = 11.dp
private val HeaderHeight = 34.dp
private val RingSize = 64.dp
private val RingStroke = 3.5.dp
private val BarHeight = 50.dp
private val BarPadding = 4.dp
private val ModeIconSize = 24.dp
private val LabelGap = 7.dp
/** 选中的一格比其他的多出的宽度，按其他一格的比例算。 */
private const val SELECTED_EXTRA = 0.7f
private val ThumbEdge =
    Brush.verticalGradient(0f to Color.White.copy(alpha = 0.08f), 0.5f to Color.Transparent)
private val PairWidth = 27.dp
private val PairHeight = 19.dp
private val PairBud = 23.dp
/** 耳机图四周有空白，往外挪一点让两只贴住两边。 */
private val PairShift = 5.dp
private val PillRingSize = 25.dp
private val PillRingStroke = 2.5.dp

private val NameStyle =
    TextStyle(
        color = IslandColors.Text,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    )
private val NoteStyle =
    TextStyle(color = IslandColors.TextSecondary, fontSize = 13.sp, lineHeight = 18.sp)
private val ValueStyle =
    TextStyle(
        color = IslandColors.Text,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = TABULAR,
    )
private val ModeStyle =
    TextStyle(
        color = IslandColors.Text,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    )
