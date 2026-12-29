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

import android.graphics.Rect
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.statusbar.phone.domain.interactor.IsAreaDark
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.delay

/**
 * Duo 极简环 ↔ 光环胶囊 状态栏指示器（Compose Canvas 纯参数化绘制）。
 *
 * - 隐藏系统电量百分比时：24dp 正圆开口环，底部沿中心线排信号点阵（双卡内外双弧），环内显示 Wi-Fi / 5G / 飞行模式。
 * - 显示百分比或插电 3 秒提示时：弹性拉展为 52dp（瓦数时 58dp）无底色光环胶囊，左网络、中分隔点/闪电、右数字/功率。
 * - 双灵动岛活动并存时：自动临时收束回 24dp 圆环，让出顶部横向空间。
 */
@Composable
fun DuoStatusBarIndicator(
    isDarkProvider: () -> IsAreaDark,
    modifier: Modifier = Modifier,
) {
    val state by DuoStatusBarStore.state.collectAsStateWithLifecycle()
    val textMeasurer = rememberTextMeasurer()

    var bounds by remember { mutableStateOf(Rect()) }
    val isDarkArea = isDarkProvider().isDarkTheme(bounds)

    // 0f = Duo 极简环，1f = 光环胶囊
    val morph by
        animateFloatAsState(
            targetValue = if (state.shouldShowCapsule) 1f else 0f,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
            label = "duoMorph",
        )

    // OLED 防烧屏：仅在绘制阶段做 <= 1dp 的周期微移，不触发布局重排
    var burnInStep by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(BURN_IN_INTERVAL_MS)
            burnInStep = (burnInStep + 1) % BURN_IN_ORBIT.size
        }
    }

    val capsuleWidthDp = if (state.showWattageInSlot) WATT_CAPSULE_WIDTH_DP else CAPSULE_WIDTH_DP
    val targetWidthDp = lerpF(RING_WIDTH_DP, capsuleWidthDp, morph).dp
    val accessibleText = remember(state) { buildContentDescription(state) }

    val fgColor = if (isDarkArea) COLOR_DARK_FG else COLOR_LIGHT_FG
    val accentColor = resolveAccentColor(state, isDarkArea, fgColor)

    Canvas(
        modifier =
            modifier
                .width(targetWidthDp)
                .height(INDICATOR_HEIGHT_DP.dp)
                .onLayoutRectChanged { relativeLayoutBounds ->
                    bounds =
                        with(relativeLayoutBounds.boundsInScreen) {
                            Rect(left, top, right, bottom)
                        }
                }
                .semantics { contentDescription = accessibleText }
    ) {
        val (shiftX, shiftY) = BURN_IN_ORBIT[burnInStep]
        val shiftPxX = shiftX.dp.toPx() * 0.5f
        val shiftPxY = shiftY.dp.toPx() * 0.5f

        translate(left = shiftPxX, top = shiftPxY) {
            if (morph < MORPH_SWITCH_THRESHOLD) {
                drawDuoRing(
                    state = state,
                    fgColor = fgColor,
                    accentColor = accentColor,
                    textMeasurer = textMeasurer,
                    contentAlpha = (1f - morph / MORPH_SWITCH_THRESHOLD).coerceIn(0f, 1f),
                )
            } else {
                val capsuleContentAlpha =
                    ((morph - MORPH_SWITCH_THRESHOLD) / (1f - MORPH_SWITCH_THRESHOLD)).coerceIn(
                        0f,
                        1f,
                    )
                drawHaloCapsule(
                    state = state,
                    fgColor = fgColor,
                    accentColor = accentColor,
                    textMeasurer = textMeasurer,
                    contentAlpha = capsuleContentAlpha,
                )
            }
        }
    }
}

private fun DrawScope.drawDuoRing(
    state: DuoStatusBarState,
    fgColor: Color,
    accentColor: Color,
    textMeasurer: TextMeasurer,
    contentAlpha: Float,
) {
    val w = size.width
    val h = size.height
    val cx = w / 2f
    val cy = h / 2f
    val minDim = min(w, h)
    val strokeW = 1.85.dp.toPx()
    val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val hasSims = !state.isAirplaneMode && state.sims.isNotEmpty()
    val dualSim = hasSims && state.sims.size >= 2
    val r = if (dualSim) minDim * 0.39f else minDim * 0.42f

    val levelFrac = ((state.batteryLevel ?: 0).coerceIn(0, 100)) / 100f
    val arcRectTopLeft = Offset(cx - r, cy - r)
    val arcSize = Size(r * 2f, r * 2f)

    if (hasSims) {
        val startAngle = 150f
        val totalSweep = 240f // 底部留 120° 开口排信号点
        val endAngle = startAngle + totalSweep
        val fillEnd = startAngle + totalSweep * levelFrac

        if (state.isCharging) {
            val gapA = 253f
            val gapB = 287f
            drawArc(
                color = accentColor.copy(alpha = 0.26f),
                startAngle = startAngle,
                sweepAngle = gapA - startAngle,
                useCenter = false,
                topLeft = arcRectTopLeft,
                size = arcSize,
                style = stroke,
            )
            drawArc(
                color = accentColor.copy(alpha = 0.26f),
                startAngle = gapB,
                sweepAngle = endAngle - gapB,
                useCenter = false,
                topLeft = arcRectTopLeft,
                size = arcSize,
                style = stroke,
            )
            if (fillEnd > startAngle + 0.5f) {
                val leftEnd = min(fillEnd, gapA)
                drawArc(
                    color = accentColor,
                    startAngle = startAngle,
                    sweepAngle = leftEnd - startAngle,
                    useCenter = false,
                    topLeft = arcRectTopLeft,
                    size = arcSize,
                    style = stroke,
                )
            }
            if (fillEnd > gapB + 0.5f) {
                val rightEnd = min(fillEnd, endAngle)
                drawArc(
                    color = accentColor,
                    startAngle = gapB,
                    sweepAngle = rightEnd - gapB,
                    useCenter = false,
                    topLeft = arcRectTopLeft,
                    size = arcSize,
                    style = stroke,
                )
            }
            drawBoltGlyph(
                cx = cx,
                cy = cy - r,
                height = 6.8.dp.toPx(),
                color = accentColor,
            )
        } else {
            drawArc(
                color = accentColor.copy(alpha = 0.26f),
                startAngle = startAngle,
                sweepAngle = totalSweep,
                useCenter = false,
                topLeft = arcRectTopLeft,
                size = arcSize,
                style = stroke,
            )
            if (levelFrac > 0f) {
                drawArc(
                    color = accentColor,
                    startAngle = startAngle,
                    sweepAngle = totalSweep * levelFrac,
                    useCenter = false,
                    topLeft = arcRectTopLeft,
                    size = arcSize,
                    style = stroke,
                )
            }
        }

        // 底部开口信号点阵（严格沿圆环中心线弧排）
        if (dualSim) {
            val primary = state.sims[0]
            val secondary = state.sims[1]
            drawCurvedDots(
                cx = cx,
                cy = cy,
                radius = r - 1.2.dp.toPx(),
                dotRadius = 1.05.dp.toPx(),
                sim = primary,
                fgColor = fgColor,
                activeAlpha = 1f,
            )
            drawCurvedDots(
                cx = cx,
                cy = cy,
                radius = r + 1.4.dp.toPx(),
                dotRadius = 0.82.dp.toPx(),
                sim = secondary,
                fgColor = fgColor,
                activeAlpha = 0.92f,
            )
        } else {
            drawCurvedDots(
                cx = cx,
                cy = cy,
                radius = r,
                dotRadius = 1.15.dp.toPx(),
                sim = state.sims[0],
                fgColor = fgColor,
                activeAlpha = 1f,
            )
        }
    } else {
        // 无 SIM 卡或飞行模式：闭合 360° 进度环
        if (state.isCharging) {
            val startLeft = 287f
            val sweepTotal = 326f
            drawArc(
                color = accentColor.copy(alpha = 0.26f),
                startAngle = startLeft,
                sweepAngle = sweepTotal,
                useCenter = false,
                topLeft = arcRectTopLeft,
                size = arcSize,
                style = stroke,
            )
            if (levelFrac > 0f) {
                drawArc(
                    color = accentColor,
                    startAngle = startLeft,
                    sweepAngle = sweepTotal * levelFrac,
                    useCenter = false,
                    topLeft = arcRectTopLeft,
                    size = arcSize,
                    style = stroke,
                )
            }
            drawBoltGlyph(
                cx = cx,
                cy = cy - r,
                height = 6.8.dp.toPx(),
                color = accentColor,
            )
        } else {
            drawArc(
                color = accentColor.copy(alpha = 0.26f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = arcRectTopLeft,
                size = arcSize,
                style = stroke,
            )
            if (levelFrac > 0f) {
                drawArc(
                    color = accentColor,
                    startAngle = 270f,
                    sweepAngle = 360f * levelFrac,
                    useCenter = false,
                    topLeft = arcRectTopLeft,
                    size = arcSize,
                    style = stroke,
                )
            }
        }
    }

    // 环内中心内容
    val innerAlpha = contentAlpha
    val centerY = if (dualSim) cy - 0.5.dp.toPx() else cy
    when {
        state.isAirplaneMode -> {
            drawAirplaneGlyph(cx, centerY, 9.5.dp.toPx(), fgColor.copy(alpha = innerAlpha))
        }
        state.wifiConnected -> {
            drawWifiGlyph(
                cx = cx,
                cy = centerY,
                widthPx = 9.8.dp.toPx(),
                color = fgColor.copy(alpha = innerAlpha),
                level = state.wifiLevel,
                noInternet = state.wifiNoInternet,
            )
        }
        state.sims.isNotEmpty() -> {
            drawCenteredLabel(
                textMeasurer = textMeasurer,
                text = state.sims[0].networkType,
                cx = cx,
                cy = centerY,
                fontSizeSp = if (state.sims[0].networkType.length >= 3) 6.4f else 7.2f,
                color = fgColor.copy(alpha = innerAlpha),
                weight = FontWeight.ExtraBold,
            )
        }
        else -> {
            val pctText = state.batteryLevel?.toString() ?: "--"
            val numColor =
                if (state.isCharging || state.isPowerSave || state.isCritical) accentColor else fgColor
            drawCenteredLabel(
                textMeasurer = textMeasurer,
                text = pctText,
                cx = cx,
                cy = centerY,
                fontSizeSp = if (pctText.length >= 3) 6.6f else 7.8f,
                color = numColor.copy(alpha = innerAlpha),
                weight = FontWeight.Bold,
            )
        }
    }
}

private fun DrawScope.drawHaloCapsule(
    state: DuoStatusBarState,
    fgColor: Color,
    accentColor: Color,
    textMeasurer: TextMeasurer,
    contentAlpha: Float,
) {
    val w = size.width
    val h = size.height
    val strokeW = 1.75.dp.toPx()
    val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val capH = 18.2.dp.toPx().coerceAtMost(h - strokeW)
    val left = strokeW * 0.7f
    val right = w - strokeW * 0.7f
    val cw = (right - left).coerceAtLeast(capH)
    val top = (h - capH) / 2f
    val bottom = top + capH
    val r = capH / 2f
    val cx = (left + right) / 2f
    val cy = (top + bottom) / 2f
    val straightLeft = left + r
    val straightRight = right - r

    val hasSims = !state.isAirplaneMode && state.sims.isNotEmpty()
    val dualSim = hasSims && state.sims.size >= 2
    val levelFrac = ((state.batteryLevel ?: 0).coerceIn(0, 100)) / 100f
    val gapHalf = (if (dualSim) 9.0f else 9.8f).dp.toPx()

    if (dualSim) {
        val leftHalf =
            buildList {
                if (cx - gapHalf > straightLeft) {
                    add(StadiumSeg.Line(Offset(cx - gapHalf, bottom), Offset(straightLeft, bottom)))
                }
                add(StadiumSeg.Arc(Offset(straightLeft, cy), r, 90f, 180f))
                if (cx - gapHalf > straightLeft) {
                    add(StadiumSeg.Line(Offset(straightLeft, top), Offset(cx - gapHalf, top)))
                }
            }
        val rightHalf =
            buildList {
                if (straightRight > cx + gapHalf) {
                    add(StadiumSeg.Line(Offset(cx + gapHalf, top), Offset(straightRight, top)))
                }
                add(StadiumSeg.Arc(Offset(straightRight, cy), r, 270f, 180f))
                if (straightRight > cx + gapHalf) {
                    add(StadiumSeg.Line(Offset(straightRight, bottom), Offset(cx + gapHalf, bottom)))
                }
            }
        drawStadiumSegments(leftHalf, 0f, 1f, accentColor.copy(alpha = 0.25f), stroke)
        drawStadiumSegments(rightHalf, 0f, 1f, accentColor.copy(alpha = 0.25f), stroke)
        val leftFill = (levelFrac * 2f).coerceIn(0f, 1f)
        val rightFill = ((levelFrac - 0.5f) * 2f).coerceIn(0f, 1f)
        if (leftFill > 0f) drawStadiumSegments(leftHalf, 0f, leftFill, accentColor, stroke)
        if (rightFill > 0f) drawStadiumSegments(rightHalf, 0f, rightFill, accentColor, stroke)

        // 上排主卡（点略大），下排副卡（点略小）
        drawStraightDots(cx, top, 1.12.dp.toPx(), state.sims[0], fgColor, 1f)
        drawStraightDots(cx, bottom, 0.90.dp.toPx(), state.sims[1], fgColor, 0.92f)
    } else if (hasSims) {
        val singlePath =
            buildList {
                if (cx - gapHalf > straightLeft) {
                    add(StadiumSeg.Line(Offset(cx - gapHalf, bottom), Offset(straightLeft, bottom)))
                }
                add(StadiumSeg.Arc(Offset(straightLeft, cy), r, 90f, 180f))
                if (straightRight > straightLeft) {
                    add(StadiumSeg.Line(Offset(straightLeft, top), Offset(straightRight, top)))
                }
                add(StadiumSeg.Arc(Offset(straightRight, cy), r, 270f, 180f))
                if (straightRight > cx + gapHalf) {
                    add(StadiumSeg.Line(Offset(straightRight, bottom), Offset(cx + gapHalf, bottom)))
                }
            }
        drawStadiumSegments(singlePath, 0f, 1f, accentColor.copy(alpha = 0.25f), stroke)
        if (levelFrac > 0f) drawStadiumSegments(singlePath, 0f, levelFrac, accentColor, stroke)

        drawStraightDots(cx, bottom, 1.12.dp.toPx(), state.sims[0], fgColor, 1f)
    } else {
        val closedPath =
            buildList {
                if (cx > straightLeft) {
                    add(StadiumSeg.Line(Offset(cx, bottom), Offset(straightLeft, bottom)))
                }
                add(StadiumSeg.Arc(Offset(straightLeft, cy), r, 90f, 180f))
                if (straightRight > straightLeft) {
                    add(StadiumSeg.Line(Offset(straightLeft, top), Offset(straightRight, top)))
                }
                add(StadiumSeg.Arc(Offset(straightRight, cy), r, 270f, 180f))
                if (straightRight > cx) {
                    add(StadiumSeg.Line(Offset(straightRight, bottom), Offset(cx, bottom)))
                }
            }
        drawStadiumSegments(closedPath, 0f, 1f, accentColor.copy(alpha = 0.25f), stroke)
        if (levelFrac > 0f) drawStadiumSegments(closedPath, 0f, levelFrac, accentColor, stroke)
    }

    // 胶囊内部双槽位（左：网络；中：分隔点/闪电；右：电量数字/功率）
    val slot1X = left + cw * 0.29f
    val midX = if (state.showWattageInSlot) left + cw * 0.47f else left + cw * 0.50f
    val slot2X = if (state.showWattageInSlot) left + cw * 0.72f else left + cw * 0.71f

    when {
        state.isAirplaneMode -> {
            drawAirplaneGlyph(slot1X, cy, 9.2.dp.toPx(), fgColor.copy(alpha = contentAlpha))
        }
        state.wifiConnected -> {
            drawWifiGlyph(
                cx = slot1X,
                cy = cy,
                widthPx = 9.8.dp.toPx(),
                color = fgColor.copy(alpha = contentAlpha),
                level = state.wifiLevel,
                noInternet = state.wifiNoInternet,
            )
        }
        state.sims.isNotEmpty() -> {
            drawCenteredLabel(
                textMeasurer = textMeasurer,
                text = state.sims[0].networkType,
                cx = slot1X,
                cy = cy,
                fontSizeSp = if (state.sims[0].networkType.length >= 3) 6.6f else 7.6f,
                color = fgColor.copy(alpha = contentAlpha),
                weight = FontWeight.ExtraBold,
            )
        }
    }

    if (state.isCharging) {
        drawBoltGlyph(
            cx = midX,
            cy = cy,
            height = 7.4.dp.toPx(),
            color = accentColor.copy(alpha = contentAlpha),
        )
    } else {
        drawCircle(
            color = fgColor.copy(alpha = 0.36f * contentAlpha),
            radius = 0.9.dp.toPx(),
            center = Offset(midX, cy),
        )
    }

    val rightText =
        if (state.showWattageInSlot) {
            "${state.chargingWatts}W"
        } else {
            state.batteryLevel?.toString() ?: "--"
        }
    val rightColor =
        if (state.isCharging || state.isPowerSave || state.isCritical) accentColor else fgColor
    val rightFontSp =
        when {
            state.showWattageInSlot -> 7.4f
            rightText.length >= 3 -> 7.2f
            else -> 8.2f
        }
    drawCenteredLabel(
        textMeasurer = textMeasurer,
        text = rightText,
        cx = slot2X,
        cy = cy,
        fontSizeSp = rightFontSp,
        color = rightColor.copy(alpha = contentAlpha),
        weight = FontWeight.Bold,
    )
}

private fun DrawScope.drawCurvedDots(
    cx: Float,
    cy: Float,
    radius: Float,
    dotRadius: Float,
    sim: DuoSimSignal,
    fgColor: Color,
    activeAlpha: Float,
) {
    val count = sim.numberOfLevels.coerceIn(4, 5)
    val startDeg = if (count == 5) 128f else 123f
    val endDeg = if (count == 5) 52f else 57f
    val step = if (count > 1) (startDeg - endDeg) / (count - 1) else 0f
    for (i in 0 until count) {
        val deg = startDeg - step * i
        val rad = deg * PI / 180.0
        val x = cx + (radius * cos(rad)).toFloat()
        val y = cy + (radius * sin(rad)).toFloat()
        val active = i < sim.level
        drawCircle(
            color = fgColor.copy(alpha = if (active) activeAlpha else 0.28f),
            radius = dotRadius,
            center = Offset(x, y),
        )
    }
}

private fun DrawScope.drawStraightDots(
    cx: Float,
    y: Float,
    dotRadius: Float,
    sim: DuoSimSignal,
    fgColor: Color,
    activeAlpha: Float,
) {
    val count = sim.numberOfLevels.coerceIn(4, 5)
    val spacing = (if (count == 5) 3.0f else 3.5f).dp.toPx()
    val totalSpan = spacing * (count - 1)
    val startX = cx - totalSpan / 2f
    for (i in 0 until count) {
        val active = i < sim.level
        drawCircle(
            color = fgColor.copy(alpha = if (active) activeAlpha else 0.28f),
            radius = dotRadius,
            center = Offset(startX + i * spacing, y),
        )
    }
}

private fun DrawScope.drawWifiGlyph(
    cx: Float,
    cy: Float,
    widthPx: Float,
    color: Color,
    level: Int,
    noInternet: Boolean,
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

    if (noInternet) {
        drawCircle(
            color = color,
            radius = strokeW * 0.65f,
            center = Offset(cx + widthPx * 0.44f, bottomY - strokeW * 0.3f),
        )
    }
}

private fun DrawScope.drawBoltGlyph(cx: Float, cy: Float, height: Float, color: Color) {
    val s = height / 10f
    val path =
        Path().apply {
            moveTo(cx + 0.8f * s, cy - 4.8f * s)
            lineTo(cx - 3.1f * s, cy + 0.4f * s)
            lineTo(cx - 0.2f * s, cy + 0.4f * s)
            lineTo(cx - 1.0f * s, cy + 4.8f * s)
            lineTo(cx + 3.2f * s, cy - 0.6f * s)
            lineTo(cx + 0.3f * s, cy - 0.6f * s)
            close()
        }
    drawPath(path = path, color = color)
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

private fun DrawScope.drawCenteredLabel(
    textMeasurer: TextMeasurer,
    text: String,
    cx: Float,
    cy: Float,
    fontSizeSp: Float,
    color: Color,
    weight: FontWeight,
) {
    val layout =
        textMeasurer.measure(
            text = text,
            style =
                TextStyle(
                    color = color,
                    fontSize = fontSizeSp.sp,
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

/** 参数化跑道形分段，避免依赖 PathMeasure 实现细节。 */
private sealed class StadiumSeg(val length: Float) {
    class Line(val start: Offset, val end: Offset) :
        StadiumSeg(
            kotlin.math.hypot((end.x - start.x).toDouble(), (end.y - start.y).toDouble()).toFloat()
        )

    class Arc(val center: Offset, val radius: Float, val startAngle: Float, val sweepAngle: Float) :
        StadiumSeg((kotlin.math.abs(sweepAngle) * PI / 180.0 * radius).toFloat())
}

private fun DrawScope.drawStadiumSegments(
    segments: List<StadiumSeg>,
    startFrac: Float,
    endFrac: Float,
    color: Color,
    stroke: Stroke,
) {
    val totalLen = segments.sumOf { it.length.toDouble() }.toFloat()
    if (totalLen <= 0.001f || endFrac <= startFrac) return
    val drawStart = totalLen * startFrac.coerceIn(0f, 1f)
    val drawEnd = totalLen * endFrac.coerceIn(0f, 1f)

    var cursor = 0f
    for (seg in segments) {
        val segEnd = cursor + seg.length
        if (seg.length > 0.001f && segEnd > drawStart && cursor < drawEnd) {
            val localStart = ((drawStart - cursor) / seg.length).coerceIn(0f, 1f)
            val localEnd = ((drawEnd - cursor) / seg.length).coerceIn(0f, 1f)
            when (seg) {
                is StadiumSeg.Line -> {
                    val p0 =
                        Offset(
                            lerpF(seg.start.x, seg.end.x, localStart),
                            lerpF(seg.start.y, seg.end.y, localStart),
                        )
                    val p1 =
                        Offset(
                            lerpF(seg.start.x, seg.end.x, localEnd),
                            lerpF(seg.start.y, seg.end.y, localEnd),
                        )
                    drawLine(
                        color = color,
                        start = p0,
                        end = p1,
                        strokeWidth = stroke.width,
                        cap = stroke.cap,
                    )
                }
                is StadiumSeg.Arc -> {
                    val a0 = seg.startAngle + seg.sweepAngle * localStart
                    val sweep = seg.sweepAngle * (localEnd - localStart)
                    drawArc(
                        color = color,
                        startAngle = a0,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = Offset(seg.center.x - seg.radius, seg.center.y - seg.radius),
                        size = Size(seg.radius * 2f, seg.radius * 2f),
                        style = stroke,
                    )
                }
            }
        }
        cursor = segEnd
    }
}

private fun resolveAccentColor(state: DuoStatusBarState, isDarkArea: Boolean, fg: Color): Color =
    when {
        state.isCharging || state.isBatteryDefender ->
            if (isDarkArea) COLOR_CHARGING_DARK else COLOR_CHARGING_LIGHT
        state.isPowerSave -> if (isDarkArea) COLOR_POWERSAVE_DARK else COLOR_POWERSAVE_LIGHT
        state.isCritical || (state.batteryLevel != null && state.batteryLevel <= 20) ->
            if (isDarkArea) COLOR_LOW_DARK else COLOR_LOW_LIGHT
        else -> fg
    }

private fun buildContentDescription(state: DuoStatusBarState): String {
    val parts = ArrayList<String>(4)
    val level = state.batteryLevel
    if (level != null) {
        parts.add(if (state.isCharging) "电量 $level%，充电中" else "电量 $level%")
    }
    if (state.showWattageInSlot) {
        parts.add("${state.chargingWatts}瓦")
    }
    when {
        state.isAirplaneMode -> parts.add("飞行模式")
        state.wifiConnected -> parts.add("WLAN 已连接")
        state.sims.isNotEmpty() -> parts.add(state.sims[0].networkType)
    }
    return parts.joinToString("，")
}

private fun lerpF(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

private const val INDICATOR_HEIGHT_DP = 22f
private const val RING_WIDTH_DP = 24f
private const val CAPSULE_WIDTH_DP = 52f
private const val WATT_CAPSULE_WIDTH_DP = 58f
private const val MORPH_SWITCH_THRESHOLD = 0.20f
private const val BURN_IN_INTERVAL_MS = 60_000L

private val COLOR_DARK_FG = Color(0xFFF1F2F5)
private val COLOR_LIGHT_FG = Color(0xFF15171B)
private val COLOR_CHARGING_DARK = Color(0xFF5FD08A)
private val COLOR_CHARGING_LIGHT = Color(0xFF1FA84B)
private val COLOR_POWERSAVE_DARK = Color(0xFFFFC917)
private val COLOR_POWERSAVE_LIGHT = Color(0xFFD69200)
private val COLOR_LOW_DARK = Color(0xFFFF5E57)
private val COLOR_LOW_LIGHT = Color(0xFFD02B22)

// 12 步微移轨道（单位 dp，实际乘 0.5 控制在 ±0.6dp 以内）
private val BURN_IN_ORBIT =
    arrayOf(
        0f to 0f,
        1.0f to -0.6f,
        -0.9f to 0.7f,
        0.7f to 0.8f,
        -1.0f to -0.7f,
        1.1f to 0f,
        -0.6f to 0.9f,
        0.6f to -0.9f,
        -1.1f to 0.2f,
        0.8f to -0.5f,
        -0.7f to -0.8f,
        0.4f to 0.7f,
    )
