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

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.ext.ui.extPressScale
import java.text.NumberFormat
import kotlinx.coroutines.launch

/** 贴近屏幕底部的弹窗。支持弹簧滑出、跟手下拉关闭与向上 15% 阻力回弹。 */
@Composable
fun BottomCard(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val colors = ExtColors.current
    val dark = isSystemInDarkTheme()
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val defaultOffsetPx = with(density) { DEFAULT_SHEET_OFFSET.toPx() }
    var sheetHeightPx by remember { mutableFloatStateOf(defaultOffsetPx) }
    val offsetY = remember {
        Animatable(if (ValueAnimator.areAnimatorsEnabled()) defaultOffsetPx else 0f)
    }
    var dismissing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (ValueAnimator.areAnimatorsEnabled()) {
            offsetY.animateTo(0f, ExtMotion.open())
        } else {
            offsetY.snapTo(0f)
        }
    }

    fun dismissWithMotion(initialVelocity: Float = 0f, fromDrag: Boolean = false) {
        if (dismissing) return
        dismissing = true
        if (fromDrag) ExtHaptics.thresholdCancel(view)
        if (!ValueAnimator.areAnimatorsEnabled()) {
            currentOnDismiss()
            return
        }
        scope.launch {
            offsetY.animateTo(
                targetValue = sheetHeightPx.coerceAtLeast(defaultOffsetPx),
                animationSpec = ExtMotion.close(),
                initialVelocity = initialVelocity,
            )
            currentOnDismiss()
        }
    }

    val scrimBase = if (dark) SCRIM_DARK else SCRIM_LIGHT
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer {
                val p = (1f - offsetY.value / sheetHeightPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                alpha = p
            }
            .background(scrimBase)
            .pointerInput(Unit) { detectTapGestures { dismissWithMotion() } },
    )
    Box(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets(bottom = 28.dp)))
            .padding(start = 12.dp, end = 12.dp, top = 12.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.widthIn(max = MAX_WIDTH)
                .fillMaxWidth()
                .onSizeChanged { size ->
                    if (size.height > 0) sheetHeightPx = size.height.toFloat()
                }
                .graphicsLayer { translationY = offsetY.value }
                // 点在卡片空白处不关闭
                .pointerInput(Unit) { detectTapGestures {} }
                .pointerInput(Unit) {
                    var rawOffset = 0f
                    val velocityTracker = VelocityTracker()
                    detectVerticalDragGestures(
                        onDragStart = {
                            if (dismissing) return@detectVerticalDragGestures
                            rawOffset = offsetY.value
                            velocityTracker.resetTracking()
                            scope.launch { offsetY.stop() }
                        },
                        onVerticalDrag = { change, amount ->
                            if (dismissing) return@detectVerticalDragGestures
                            rawOffset += amount
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            val visual = if (rawOffset < 0f) rawOffset * OVERDRAG_FACTOR else rawOffset
                            scope.launch { offsetY.snapTo(visual) }
                        },
                        onDragEnd = {
                            if (dismissing) return@detectVerticalDragGestures
                            val vy = velocityTracker.calculateVelocity().y
                            val dismissVelocity = DISMISS_VELOCITY.toPx()
                            val dismissDistance = DISMISS_DISTANCE.toPx()
                            if (vy > dismissVelocity || rawOffset > dismissDistance) {
                                dismissWithMotion(initialVelocity = vy, fromDrag = true)
                            } else {
                                scope.launch {
                                    offsetY.animateTo(
                                        0f,
                                        ExtMotion.close(),
                                        initialVelocity = vy,
                                    )
                                }
                            }
                        },
                        onDragCancel = {
                            if (!dismissing) {
                                scope.launch { offsetY.animateTo(0f, ExtMotion.close()) }
                            }
                        },
                    )
                }
                .clip(RoundedCornerShape(32.dp))
                .background(colors.sheet)
                .semantics { paneTitle = title }
                .padding(start = 20.dp, top = 10.dp, end = 20.dp, bottom = 20.dp)
        ) {
            // 与控制中心的弹窗相同的拖动条，提示可以下拉关闭
            Box(
                Modifier.align(Alignment.CenterHorizontally)
                    .padding(bottom = 14.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background((if (dark) HANDLE_DARK else HANDLE_LIGHT).copy(alpha = 0.65f))
            )
            Text(
                title,
                Modifier.fillMaxWidth(),
                color = colors.text,
                textAlign = TextAlign.Center,
                style = text(19, 26, FontWeight.SemiBold),
            )
            content()
        }
    }
}

/** 一行音量：左边图标，右边名称、百分比和滑块。 */
@Composable
fun LevelRow(
    label: String,
    value: Float,
    onChange: (Float) -> Unit,
    onFinished: (Float) -> Unit,
    enabled: Boolean = true,
    /** 不能调节的原因，代替百分比显示。 */
    message: String? = null,
    /** 代替百分比显示的文字，例如最低档仍会响时写“最低”。 */
    valueText: String? = null,
    steps: Int = 0,
    description: String = label,
    icon: @Composable () -> Unit,
) {
    val colors = ExtColors.current
    val percent = valueText ?: NumberFormat.getPercentInstance().format(value)
    Row(
        Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f),
        horizontalArrangement = spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Column(Modifier.weight(1f), spacedBy(6.dp)) {
            Row(horizontalArrangement = spacedBy(12.dp)) {
                Text(
                    label,
                    Modifier.weight(1f).alignByBaseline(),
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = text(16, 22, FontWeight.Medium),
                )
                Text(
                    if (enabled) percent else message ?: percent,
                    Modifier.alignByBaseline(),
                    color = colors.textSecondary,
                    maxLines = 1,
                    style = text(14, 22, FontWeight.Normal).copy(fontFeatureSettings = "tnum"),
                )
            }
            FlatSlider(
                value,
                description,
                onChange,
                onFinished,
                enabled = enabled,
                state = if (enabled) percent else message ?: percent,
                steps = steps,
            )
        }
    }
}

/** 弹窗底部并排的两个按钮。 */
@Composable
fun CardButtons(
    secondary: String,
    onSecondary: () -> Unit,
    primary: String,
    onPrimary: () -> Unit,
) {
    val colors = ExtColors.current
    Row(horizontalArrangement = spacedBy(12.dp)) {
        CardButton(secondary, colors.fill, colors.text, onSecondary, Modifier.weight(1f))
        CardButton(primary, colors.accent, Color.White, onPrimary, Modifier.weight(1f))
    }
}

@Composable
private fun CardButton(
    label: String,
    background: Color,
    content: Color,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val view = LocalView.current
    Box(
        modifier
            .extPressScale()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(background)
            .clickable(role = Role.Button) {
                ExtHaptics.click(view)
                onClick()
            }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = content, maxLines = 1, style = text(16, 22, FontWeight.Medium))
    }
}

private fun text(size: Int, lineHeight: Int, weight: FontWeight) =
    TextStyle(fontSize = size.sp, lineHeight = lineHeight.sp, fontWeight = weight)

private val MAX_WIDTH = 480.dp
private val DEFAULT_SHEET_OFFSET = 360.dp
private val DISMISS_DISTANCE = 110.dp
private val DISMISS_VELOCITY = 300.dp
private const val OVERDRAG_FACTOR = 0.15f
private val HANDLE_LIGHT = Color(0xFFC3C8D1)
private val HANDLE_DARK = Color(0xFF4B505A)
private val SCRIM_LIGHT = Color(0x6B0A0C12)
private val SCRIM_DARK = Color(0x99000000)
