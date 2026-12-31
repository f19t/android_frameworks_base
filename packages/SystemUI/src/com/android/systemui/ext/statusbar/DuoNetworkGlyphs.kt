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

package com.android.systemui.ext.statusbar

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.hypot

/**
 * 画网络位置：一个主图形，最多带一个小标记。圆环中心和胶囊左侧共用。
 *
 * @param enter 切换图形时的入场进度，0 到 1。
 */
internal fun DrawScope.drawNetworkMark(
    mark: DuoNetworkMark,
    cx: Float,
    cy: Float,
    wifiLevel: Int,
    labelSizeDp: Float,
    color: Color,
    textMeasurer: TextMeasurer,
    enter: Float,
) {
    val tint = color.copy(alpha = color.alpha * enter)
    fun DrawScope.icon(x: Float, y: Float, wifiSizeDp: Float = 9.8f) =
        drawNetworkIcon(mark, x, y, wifiLevel, wifiSizeDp, labelSizeDp, tint, textMeasurer)

    scale(0.6f + 0.4f * enter, pivot = Offset(cx, cy)) {
        when (mark.badge) {
            DuoNetworkBadge.NONE -> icon(cx, cy)
            DuoNetworkBadge.VPN,
            DuoNetworkBadge.VPN_UNVALIDATED -> {
                icon(cx, cy - 2.6.dp.toPx(), wifiSizeDp = 8.8f)
                val dim = if (mark.badge == DuoNetworkBadge.VPN) 1f else 0.45f
                drawKeyGlyph(
                    cx,
                    cy + 4.4.dp.toPx(),
                    7.2.dp.toPx(),
                    tint.copy(alpha = tint.alpha * dim),
                )
            }
            DuoNetworkBadge.NO_INTERNET,
            DuoNetworkBadge.AIRPLANE -> {
                val badge = Offset(cx + 4.5.dp.toPx(), cy + 3.1.dp.toPx())
                val isPlane = mark.badge == DuoNetworkBadge.AIRPLANE
                // 在小标记周围挖空，避免和主图形糊成一团
                val gap = (if (isPlane) 3.5f else 2.6f).dp.toPx()
                val hole = Path().apply { addOval(Rect(badge, gap)) }
                clipPath(hole, clipOp = ClipOp.Difference) {
                    icon(cx - 0.7.dp.toPx(), cy - 0.5.dp.toPx())
                }
                if (isPlane) {
                    drawAirplaneGlyph(badge.x, badge.y, 5.6.dp.toPx(), tint)
                } else {
                    drawExclamationGlyph(badge, tint)
                }
            }
        }
    }
}

private fun DrawScope.drawNetworkIcon(
    mark: DuoNetworkMark,
    cx: Float,
    cy: Float,
    wifiLevel: Int,
    wifiSizeDp: Float,
    labelSizeDp: Float,
    color: Color,
    textMeasurer: TextMeasurer,
) {
    when (mark.icon) {
        DuoNetworkIcon.NONE -> Unit
        DuoNetworkIcon.WIFI -> drawWifiGlyph(cx, cy, wifiSizeDp.dp.toPx(), color, wifiLevel)
        DuoNetworkIcon.HOTSPOT_CLIENT -> drawLinkGlyph(cx, cy, 11.6.dp.toPx(), color)
        DuoNetworkIcon.HOTSPOT -> drawHotspotGlyph(cx, cy, 11.6.dp.toPx(), color)
        DuoNetworkIcon.AIRPLANE -> drawAirplaneGlyph(cx, cy, 9.5.dp.toPx(), color)
        DuoNetworkIcon.BARS -> drawBarsGlyph(cx, cy, 9.dp.toPx(), color, noService = false)
        DuoNetworkIcon.NO_SERVICE -> drawBarsGlyph(cx, cy, 9.dp.toPx(), color, noService = true)
        DuoNetworkIcon.VPN -> drawKeyGlyph(cx, cy, 11.dp.toPx(), color)
        DuoNetworkIcon.SOS ->
            drawCenteredLabel(textMeasurer, "SOS", cx, cy, 5.7f, color, FontWeight.ExtraBold)
        DuoNetworkIcon.LABEL ->
            drawCenteredLabel(
                textMeasurer = textMeasurer,
                text = mark.label,
                cx = cx,
                cy = cy,
                fontSizeDp = if (mark.label.length >= 3) 6.4f else labelSizeDp,
                color = color,
                weight = FontWeight.ExtraBold,
            )
    }
}

private fun DrawScope.drawWifiGlyph(
    cx: Float,
    cy: Float,
    widthPx: Float,
    color: Color,
    level: Int,
) {
    val strokeW = (widthPx * 0.135f).coerceAtLeast(1.1f)
    val dotR = strokeW * 0.72f
    val bottomY = cy + widthPx * 0.30f

    // 底部圆点（level >= 1）
    drawCircle(
        color = color.copy(alpha = if (level >= 1) color.alpha else color.alpha * 0.30f),
        radius = dotR,
        center = Offset(cx, bottomY),
    )

    // 中弧（level >= 2）
    val rMid = widthPx * 0.35f
    drawArc(
        color = color.copy(alpha = if (level >= 2) color.alpha else color.alpha * 0.30f),
        startAngle = 225f,
        sweepAngle = 90f,
        useCenter = false,
        topLeft = Offset(cx - rMid, bottomY - rMid),
        size = Size(rMid * 2f, rMid * 2f),
        style = Stroke(width = strokeW, cap = StrokeCap.Round),
    )

    // 外弧（level >= 3）
    val rOut = widthPx * 0.62f
    drawArc(
        color = color.copy(alpha = if (level >= 3) color.alpha else color.alpha * 0.30f),
        startAngle = 225f,
        sweepAngle = 90f,
        useCenter = false,
        topLeft = Offset(cx - rOut, bottomY - rOut),
        size = Size(rOut * 2f, rOut * 2f),
        style = Stroke(width = strokeW, cap = StrokeCap.Round),
    )
}

/** 两节链环：连着别人的热点。 */
private fun DrawScope.drawLinkGlyph(cx: Float, cy: Float, widthPx: Float, color: Color) {
    val s = widthPx / 11f
    val r = 2.5f * s
    val path =
        Path().apply {
            moveTo(cx - 1.3f * s, cy - r)
            lineTo(cx - 2.9f * s, cy - r)
            arcTo(Rect(Offset(cx - 2.9f * s, cy), r), 270f, -180f, false)
            lineTo(cx - 1.3f * s, cy + r)
            moveTo(cx + 1.3f * s, cy - r)
            lineTo(cx + 2.9f * s, cy - r)
            arcTo(Rect(Offset(cx + 2.9f * s, cy), r), 270f, 180f, false)
            lineTo(cx + 1.3f * s, cy + r)
            moveTo(cx - 1.9f * s, cy)
            lineTo(cx + 1.9f * s, cy)
        }
    rotate(-38f, pivot = Offset(cx, cy)) {
        drawPath(path, color, style = Stroke(width = 1.35.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** 中间一点向两侧发射：自己开着热点。 */
private fun DrawScope.drawHotspotGlyph(cx: Float, cy: Float, widthPx: Float, color: Color) {
    val s = widthPx / 12f
    val stroke = Stroke(width = 1.3.dp.toPx(), cap = StrokeCap.Round)
    drawCircle(color, radius = 1.35f * s, center = Offset(cx, cy))
    for ((radius, halfSweep) in HOTSPOT_ARCS) {
        val r = radius * s
        for (middle in HOTSPOT_SIDES) {
            drawArc(
                color = color,
                startAngle = middle - halfSweep,
                sweepAngle = halfSweep * 2f,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = stroke,
            )
        }
    }
}

/** 信号格。无服务时加一道斜线，斜线两侧留空。 */
private fun DrawScope.drawBarsGlyph(
    cx: Float,
    cy: Float,
    widthPx: Float,
    color: Color,
    noService: Boolean,
) {
    val s = widthPx / 10f
    fun DrawScope.bars() {
        BAR_HEIGHTS.forEachIndexed { i, height ->
            val x = cx + (-3.6f + 2.4f * i) * s
            drawLine(
                color = color,
                start = Offset(x, cy + 4f * s),
                end = Offset(x, cy + (4.8f - height) * s),
                strokeWidth = 1.5f * s,
                cap = StrokeCap.Round,
            )
        }
    }
    if (!noService) {
        bars()
        return
    }
    val start = Offset(cx - 4.6f * s, cy - 4.4f * s)
    val end = Offset(cx + 4.4f * s, cy + 4.8f * s)
    val length = hypot(end.x - start.x, end.y - start.y)
    val normal = Offset(start.y - end.y, end.x - start.x) / length * (1.6f * s)
    val band =
        Path().apply {
            moveTo(start.x + normal.x, start.y + normal.y)
            lineTo(end.x + normal.x, end.y + normal.y)
            lineTo(end.x - normal.x, end.y - normal.y)
            lineTo(start.x - normal.x, start.y - normal.y)
            close()
        }
    clipPath(band, clipOp = ClipOp.Difference) { bars() }
    drawLine(color, start, end, strokeWidth = 1.25f * s, cap = StrokeCap.Round)
}

/** 与系统原来的 VPN 图标同形。 */
private fun DrawScope.drawKeyGlyph(cx: Float, cy: Float, widthPx: Float, color: Color) {
    val s = widthPx / KEY_WIDTH
    withTransform({
        translate(cx - widthPx / 2f, cy - KEY_HEIGHT / 2f * s)
        scale(s, s, pivot = Offset.Zero)
    }) {
        drawPath(keyPath, color)
    }
}

private fun DrawScope.drawExclamationGlyph(center: Offset, color: Color) {
    drawLine(
        color = color,
        start = Offset(center.x, center.y - 2.3.dp.toPx()),
        end = Offset(center.x, center.y + 0.4.dp.toPx()),
        strokeWidth = 1.35.dp.toPx(),
        cap = StrokeCap.Round,
    )
    drawCircle(color, 0.78.dp.toPx(), Offset(center.x, center.y + 2.3.dp.toPx()))
}

private fun DrawScope.drawAirplaneGlyph(cx: Float, cy: Float, sizePx: Float, color: Color) {
    val s = sizePx / 10f
    val path =
        Path().apply {
            moveTo(cx, cy - 4.4f * s)
            lineTo(cx + 1.0f * s, cy - 1.2f * s)
            lineTo(cx + 4.5f * s, cy + 1.2f * s)
            lineTo(cx + 4.5f * s, cy + 2.3f * s)
            lineTo(cx + 1.0f * s, cy + 1.1f * s)
            lineTo(cx + 0.8f * s, cy + 3.2f * s)
            lineTo(cx + 2.1f * s, cy + 4.1f * s)
            lineTo(cx + 2.1f * s, cy + 4.8f * s)
            lineTo(cx, cy + 4.1f * s)
            lineTo(cx - 2.1f * s, cy + 4.8f * s)
            lineTo(cx - 2.1f * s, cy + 4.1f * s)
            lineTo(cx - 0.8f * s, cy + 3.2f * s)
            lineTo(cx - 1.0f * s, cy + 1.1f * s)
            lineTo(cx - 4.5f * s, cy + 2.3f * s)
            lineTo(cx - 4.5f * s, cy + 1.2f * s)
            lineTo(cx - 1.0f * s, cy - 1.2f * s)
            close()
        }
    drawPath(path = path, color = color)
}

internal fun DrawScope.drawCenteredLabel(
    textMeasurer: TextMeasurer,
    text: String,
    cx: Float,
    cy: Float,
    fontSizeDp: Float,
    color: Color,
    weight: FontWeight,
) {
    val layout =
        textMeasurer.measure(
            text = text,
            style =
                TextStyle(
                    color = color,
                    // 图标大小固定，文字不能跟着系统字号放大
                    fontSize = fontSizeDp.dp.toSp(),
                    fontWeight = weight,
                    fontFeatureSettings = "tnum",
                ),
            maxLines = 1,
        )
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(cx - layout.size.width / 2f, cy - layout.size.height / 2f),
    )
}

/** 半径和半张角，单位是图形自己的 12 格坐标。 */
private val HOTSPOT_ARCS = listOf(3.2f to 45f, 5.7f to 42f)
private val HOTSPOT_SIDES = floatArrayOf(0f, 180f)
private val BAR_HEIGHTS = floatArrayOf(2.6f, 4.4f, 6.2f, 8f)

private const val KEY_WIDTH = 14f
private const val KEY_HEIGHT = 8f

/** 取自 AOSP 的 stat_sys_vpn_ic。 */
private val keyPath: Path by lazy {
    PathParser()
        .parsePathString(
            "M12.75,2H7.45C6.76,0.81 5.48,0 4,0C1.79,0 0,1.79 0,4C0,6.21 1.79,8 4,8C5" +
            ".48,8 6.75,7.19 7.45,6H8.5V6.75C8.5,7.44 9.06,8 9.75,8H11.25C11.94,8 12." +
            "5,7.44 12.5,6.75V6H12.75C13.44,6 14,5.44 14,4.75V3.25C14,2.56 13.44,2 12" +
            ".75,2ZM4,5.5C3.17,5.5 2.5,4.83 2.5,4C2.5,3.17 3.17,2.5 4,2.5C4.83,2.5 5." +
            "5,3.17 5.5,4C5.5,4.83 4.83,5.5 4,5.5Z"
        )
        .toPath()
        .apply { fillType = PathFillType.EvenOdd }
}
