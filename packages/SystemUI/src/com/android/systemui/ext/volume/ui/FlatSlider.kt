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

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 横滑块，用于音量面板。可以拖动，也可以点一下直接跳到对应位置。[value] 从 0 到 1。 */
@Composable
fun FlatSlider(
    value: Float,
    label: String,
    onChange: (Float) -> Unit,
    onFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    state: String = "",
    /** 两端之间还有几级，0 表示连续。读屏软件每次调一级。 */
    steps: Int = 0,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val shown = remember { Animatable(value) }
    // 过拉弹性形变：正值表示超过 1 向结束端拉，负值表示低于 0 向起始端拉
    val overdrag = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnFinished by rememberUpdatedState(onFinished)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    var settling by remember { mutableStateOf(false) }
    // 系统回传的值会慢一步，松手后稍等再跟随，免得先弹回旧的位置
    LaunchedEffect(value, dragging) {
        if (dragging) {
            settling = true
            return@LaunchedEffect
        }
        if (settling) {
            delay(SETTLE_MS)
            settling = false
        }
        shown.animateTo(value, ExtMotion.control())
    }

    Spacer(
        modifier
            .fillMaxWidth()
            .height(HEIGHT)
            .graphicsLayer {
                val d = overdrag.value
                if (d != 0f) {
                    val amount = abs(d)
                    scaleX = 1f + amount * OVERDRAG_STRETCH_X
                    scaleY = 1f - amount * OVERDRAG_SQUASH_Y
                    val anchorStart = if (rtl) d < 0f else d >= 0f
                    transformOrigin = TransformOrigin(if (anchorStart) 0f else 1f, 0.5f)
                }
            }
            .progressSemantics(value, 0f..1f, steps)
            .semantics {
                contentDescription = label
                if (state.isNotEmpty()) stateDescription = state
                if (!enabled) disabled()
                setProgress { target ->
                    if (!enabled) return@setProgress false
                    val new = target.coerceIn(0f, 1f)
                    currentOnChange(new)
                    currentOnFinished(new)
                    true
                }
            }
            .pointerInput(enabled, rtl) {
                if (!enabled) return@pointerInput
                val direction = if (rtl) -1f else 1f
                awaitEachGesture {
                    val travel = (size.width - size.height).toFloat().coerceAtLeast(1f)
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val start =
                        awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume() }
                    if (start == null) {
                        // 没有拖动就松手，是点击；被上下滚动抢走的不算
                        val up = currentEvent.changes.firstOrNull { it.id == down.id }
                        if (up != null && up.changedToUp()) {
                            up.consume()
                            val x = if (rtl) size.width - up.position.x else up.position.x
                            val new = ((x - size.height / 2f) / travel).coerceIn(0f, 1f)
                            currentOnChange(new)
                            currentOnFinished(new)
                        }
                        return@awaitEachGesture
                    }
                    var position = shown.value
                    var rawOverdrag = 0f
                    var hitEdge = position == 0f || position == 1f
                    var lastStep = if (steps > 0) (position * (steps + 1)).roundToInt() else -1
                    dragging = true
                    try {
                        horizontalDrag(start.id) { change ->
                            val delta = direction * change.positionChange().x / travel
                            change.consume()
                            val old = position
                            val unclamped = old + delta
                            if (unclamped > 1f || unclamped < 0f) {
                                val overflow =
                                    if (unclamped > 1f) unclamped - 1f else unclamped
                                rawOverdrag =
                                    (rawOverdrag + overflow * OVERDRAG_FACTOR).coerceIn(-1f, 1f)
                                scope.launch { overdrag.snapTo(rawOverdrag) }
                            } else if (rawOverdrag != 0f) {
                                rawOverdrag = 0f
                                scope.launch { overdrag.snapTo(0f) }
                            }
                            position = unclamped.coerceIn(0f, 1f)
                            if (position == old) return@horizontalDrag
                            val atEdge = position == 0f || position == 1f
                            if (atEdge && !hitEdge) {
                                ExtHaptics.sliderEdge(view)
                            } else if (!atEdge && steps > 0) {
                                val stepIndex = (position * (steps + 1)).roundToInt()
                                if (stepIndex != lastStep) {
                                    ExtHaptics.sliderStep(view)
                                    lastStep = stepIndex
                                }
                            }
                            if (atEdge && steps > 0) {
                                lastStep = (position * (steps + 1)).roundToInt()
                            }
                            hitEdge = atEdge
                            scope.launch { shown.snapTo(position) }
                            currentOnChange(position)
                        }
                        currentOnFinished(position)
                    } finally {
                        dragging = false
                        if (rawOverdrag != 0f || overdrag.value != 0f) {
                            scope.launch { overdrag.animateTo(0f, ExtMotion.control()) }
                        }
                    }
                }
            }
            .drawBehind {
                val radius = CornerRadius(size.height / 2)
                val end = size.height + (size.width - size.height) * shown.value.coerceIn(0f, 1f)
                val knob = 11.dp.toPx()
                val center = end - size.height / 2
                drawRoundRect(colors.fill, cornerRadius = radius)
                drawRoundRect(
                    colors.accent,
                    Offset(if (rtl) size.width - end else 0f, 0f),
                    Size(end, size.height),
                    radius,
                )
                drawCircle(
                    Color.White,
                    knob,
                    Offset(if (rtl) size.width - center else center, size.height / 2),
                )
            }
    )
}

private val HEIGHT = 28.dp
private const val SETTLE_MS = 100L
private const val OVERDRAG_FACTOR = 0.15f
private const val OVERDRAG_STRETCH_X = 0.04f
private const val OVERDRAG_SQUASH_Y = 0.02f
