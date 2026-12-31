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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 随亮度变化的太阳图标。
 *
 * 亮度 0% → 100% 时：8 条圆头光芒伸长、整体转动 0°→45°、中心圆环略微变大。
 */
@Composable
internal fun DynamicSunIcon(
    tint: Color,
    progress: () -> Float,
    modifier: Modifier = Modifier,
    size: Dp = ControlCenterDimens.TileIcon,
) {
    Canvas(modifier.size(size)) {
        val p = progress().coerceIn(0f, 1f)
        val strokePx = 1.8.dp.toPx()
        val centerR = (3.0f + 1.2f * p).dp.toPx()
        val innerR = centerR + 2.4.dp.toPx()
        val rayLen = (0.6f + 2.6f * p).dp.toPx()
        val outerR = innerR + rayLen

        rotate(degrees = p * 45f, pivot = center) {
            drawCircle(
                color = tint,
                radius = centerR,
                center = center,
                style = Stroke(width = strokePx),
            )
            for (i in 0 until 8) {
                val angleRad = (i * 45.0) * PI / 180.0
                val dx = cos(angleRad).toFloat()
                val dy = sin(angleRad).toFloat()
                drawLine(
                    color = tint,
                    start = Offset(center.x + dx * innerR, center.y + dy * innerR),
                    end = Offset(center.x + dx * outerR, center.y + dy * outerR),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
