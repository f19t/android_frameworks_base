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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.brightness.domain.model.GammaBrightness
import com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel
import com.android.systemui.brightness.ui.viewmodel.Drag
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.res.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.launch

/**
 * 动态太阳图标（iOS 控制中心体验）+ 方案 C 融合式右下角 A 微标。
 *
 * 随着亮度 0% → 100% 实时变化：8 条圆头光芒径向伸缩、整体微旋 0°→45°、中心圆核微缩放。
 */
@Composable
internal fun DynamicSunIcon(
    tint: Color,
    progress: () -> Float,
    autoMode: Boolean,
    covered: Boolean,
    showAutoBadge: Boolean = true,
    size: Dp = 34.dp,
    modifier: Modifier = Modifier,
) {
    val colors = ExtColors.current
    val badgeBg by
        animateColorAsState(
            if (covered) Color.White else colors.accent,
            ExtMotion.fade(),
            label = "sun_auto_badge_bg",
        )
    val badgeText = if (covered) colors.accent else Color.White

    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size - 4.dp)) {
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
        AnimatedVisibility(
            visible = showAutoBadge && autoMode,
            enter = fadeIn(ExtMotion.fade()),
            exit = fadeOut(ExtMotion.fade()),
            modifier = Modifier.align(Alignment.BottomEnd),
        ) {
            Box(
                Modifier.size(15.dp).clip(CircleShape).background(badgeBg),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "A",
                    color = badgeText,
                    style =
                        TextStyle(
                            fontSize = 9.5.sp,
                            lineHeight = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                )
            }
        }
    }
}

/** 长按亮度滑块后弹出的亮度详情底部弹窗：动态太阳 + 横滑块 + 自动亮度开关。 */
@Composable
internal fun ControlCenterBrightnessSheet(
    viewModel: BrightnessSliderViewModel,
    onOpenDisplaySettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val min = viewModel.minBrightness.value
    val range = (viewModel.maxBrightness.value - min).coerceAtLeast(1)
    val rawFraction =
        if (viewModel.currentBrightness == BrightnessSliderViewModel.initialValue) 0f
        else ((viewModel.currentBrightness.value - min).toFloat() / range).coerceIn(0f, 1f)
    var visualProgress by remember { mutableFloatStateOf(rawFraction) }
    fun toGamma(level: Float) = GammaBrightness(min + (level * range).roundToInt())

    ControlCenterBottomSheet(
        title = stringResource(R.string.ext_cc_brightness),
        onDismiss = onDismiss,
        trailingHeader = {
            Box(
                Modifier.clip(CircleShape)
                    .background(colors.fill)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    "${(visualProgress * 100f).roundToInt()}%",
                    color = colors.textSecondary,
                    style =
                        TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                )
            }
        },
        actions = {
            SheetActionButton(
                text = stringResource(R.string.ext_cc_display_settings),
                primary = false,
                onClick = onOpenDisplaySettings,
                modifier = Modifier.weight(1f),
            )
            SheetActionButton(
                text = stringResource(R.string.ext_cc_done),
                primary = true,
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            )
        },
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(colors.fill)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalArrangement = spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DynamicSunIcon(
                tint = colors.text,
                progress = { visualProgress },
                autoMode = viewModel.autoMode,
                covered = false,
                showAutoBadge = false,
                size = 28.dp,
            )
            SheetFlatSlider(
                value = rawFraction,
                onChange = { level ->
                    visualProgress = level
                    scope.launch { viewModel.onDrag(Drag.Dragging(toGamma(level))) }
                },
                onFinished = { level ->
                    visualProgress = level
                    scope.launch { viewModel.onDrag(Drag.Stopped(toGamma(level))) }
                    viewModel.emitBrightnessTouchForFalsing()
                },
                onProgressChanged = { visualProgress = it },
                modifier = Modifier.weight(1f),
            )
        }
        Column(Modifier.padding(top = 6.dp)) {
            SheetOptionRow(
                title = stringResource(R.string.ext_cc_auto_brightness),
                subtitle = stringResource(R.string.ext_cc_auto_brightness_summary),
                active = false,
                onClick = {
                    ExtHaptics.toggle(view, !viewModel.autoMode)
                    viewModel.onIconClick()
                },
                icon = { tint ->
                    Icon(
                        painterResource(R.drawable.ic_ext_sun),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = tint,
                    )
                },
                trailing = {
                    SheetSwitch(
                        checked = viewModel.autoMode,
                        onCheckedChange = { viewModel.onIconClick() },
                    )
                },
            )
        }
    }
}
