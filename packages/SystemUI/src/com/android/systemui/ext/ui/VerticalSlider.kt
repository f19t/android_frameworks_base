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

package com.android.systemui.ext.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 竖滑块，用于亮度和音量。
 *
 * 按住后上下拖动，值按移动的距离变化，点一下不会跳到手指的位置，避免误触。[value] 从 0 到 1。
 *
 * @param steps 两端之间还有几级，0 表示连续。读屏软件每次调一级，级数少的音量不设置就调不动。
 * @param icon 图标，参数是应当使用的颜色。
 * @param onChange 拖动过程中连续调用。
 * @param onFinished 松手时调用一次。
 * @param onBlocked 不为空时不能调节，拖动或点击时调用，用来说明原因。
 */
@Composable
fun VerticalSlider(
    value: Float,
    label: String,
    onChange: (Float) -> Unit,
    onFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
    radius: Dp = 40.dp,
    steps: Int = 0,
    onBlocked: (() -> Unit)? = null,
    icon: @Composable (Color) -> Unit,
) {
    VerticalSliderCore(
        value = value,
        label = label,
        onChange = onChange,
        onFinished = onFinished,
        modifier = modifier,
        radius = radius,
        steps = steps,
        onBlocked = onBlocked,
        onIconClick = null,
        onLongPress = null,
        iconBottomPadding = ICON_BOTTOM,
    ) { tint, _, _ ->
        icon(tint)
    }
}

/**
 * 支持底部图标点击（如切换自动亮度）、长按打开详情弹窗与实时进度图标动画的竖滑块。
 * 单独命名以保持旧版 [VerticalSlider] 签名 100% 兼容。
 */
@Composable
fun InteractiveVerticalSlider(
    value: Float,
    label: String,
    onChange: (Float) -> Unit,
    onFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
    radius: Dp = 40.dp,
    steps: Int = 0,
    onBlocked: (() -> Unit)? = null,
    onIconClick: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    icon: @Composable (tint: Color, covered: Boolean, progress: () -> Float) -> Unit,
) {
    VerticalSliderCore(
        value = value,
        label = label,
        onChange = onChange,
        onFinished = onFinished,
        modifier = modifier,
        radius = radius,
        steps = steps,
        onBlocked = onBlocked,
        onIconClick = onIconClick,
        onLongPress = onLongPress,
        iconBottomPadding = INTERACTIVE_ICON_BOTTOM,
        icon = icon,
    )
}

@Composable
private fun VerticalSliderCore(
    value: Float,
    label: String,
    onChange: (Float) -> Unit,
    onFinished: (Float) -> Unit,
    modifier: Modifier,
    radius: Dp,
    steps: Int,
    onBlocked: (() -> Unit)?,
    onIconClick: (() -> Unit)?,
    onLongPress: (() -> Unit)?,
    iconBottomPadding: Dp,
    icon: @Composable (tint: Color, covered: Boolean, progress: () -> Float) -> Unit,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val shown = remember { Animatable(value) }
    // 过拉弹性形变：正值表示超过 1 向上拉，负值表示低于 0 向下拉
    val overdrag = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnFinished by rememberUpdatedState(onFinished)
    val currentOnBlocked by rememberUpdatedState(onBlocked)
    val currentOnIconClick by rememberUpdatedState(onIconClick)
    val currentOnLongPress by rememberUpdatedState(onLongPress)

    var settling by remember { mutableStateOf(false) }
    // 拖动时以手指为准。系统回传的值会慢一步，松手后稍等再跟随，免得先弹回旧的位置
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

    Box(
        modifier
            .extPressScale()
            .graphicsLayer {
                val d = overdrag.value
                if (d != 0f) {
                    val amount = abs(d)
                    scaleY = 1f + amount * OVERDRAG_STRETCH_Y
                    scaleX = 1f - amount * OVERDRAG_SQUASH_X
                    transformOrigin = TransformOrigin(0.5f, if (d >= 0f) 1f else 0f)
                }
            }
            .progressSemantics(value, 0f..1f, steps)
            .semantics {
                contentDescription = label
                if (onBlocked != null) disabled()
                setProgress { target ->
                    if (currentOnBlocked != null) return@setProgress false
                    val new = target.coerceIn(0f, 1f)
                    currentOnChange(new)
                    currentOnFinished(new)
                    true
                }
            }
            .pointerInput(Unit) {
                val iconHitZonePx = ICON_HIT_HEIGHT.toPx()
                val touchSlop = viewConfiguration.touchSlop
                val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    // 面板会拦截上下滑动用来收起，手指落在滑块上时不让它拦截
                    view.parent?.requestDisallowInterceptTouchEvent(true)

                    var longPressed = false
                    var dragStarted = false
                    val longPressJob =
                        if (currentOnLongPress != null) {
                            scope.launch {
                                delay(longPressTimeout)
                                if (!dragStarted) {
                                    longPressed = true
                                    ExtHaptics.longPress(view)
                                    currentOnLongPress?.invoke()
                                }
                            }
                        } else {
                            null
                        }

                    var startPointer = down
                    var accumulatedY = 0f
                    var releasedEarly = false
                    while (!dragStarted && !longPressed) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.changedToUpIgnoreConsumed()) {
                            releasedEarly = true
                            break
                        }
                        accumulatedY += change.positionChange().y
                        if (abs(accumulatedY) > touchSlop) {
                            dragStarted = true
                            startPointer = change
                            change.consume()
                            longPressJob?.cancel()
                            break
                        }
                    }

                    longPressJob?.cancel()

                    if (longPressed) {
                        // 长按已触发，等待手指抬起，不改动滑块数值
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (change.changedToUpIgnoreConsumed()) break
                        }
                        return@awaitEachGesture
                    }

                    if (releasedEarly || !dragStarted) {
                        val blocked = currentOnBlocked
                        if (blocked != null) {
                            blocked()
                        } else if (
                            currentOnIconClick != null &&
                                down.position.y >= size.height - iconHitZonePx
                        ) {
                            currentOnIconClick?.invoke()
                        }
                        return@awaitEachGesture
                    }

                    val blocked = currentOnBlocked
                    if (blocked != null) {
                        blocked()
                        return@awaitEachGesture
                    }

                    var position = shown.value
                    var rawOverdrag = 0f
                    var hitEdge = position == 0f || position == 1f
                    var lastStep = if (steps > 0) (position * (steps + 1)).roundToInt() else -1
                    dragging = true
                    try {
                        verticalDrag(startPointer.id) { change ->
                            val delta = -change.positionChange().y / size.height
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
                            if (position == old) return@verticalDrag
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
            .clip(RoundedCornerShape(radius))
            .background(colors.glass)
            .drawBehind {
                val height = size.height * shown.value.coerceIn(0f, 1f)
                drawRect(colors.accent, Offset(0f, size.height - height), Size(size.width, height))
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(Modifier.padding(bottom = iconBottomPadding)) {
            val covered = shown.value > COVERED
            // 图标落在已填充的部分时改成白色
            icon(if (covered) Color.White else colors.text, covered) { shown.value }
        }
    }
}

private val ICON_BOTTOM = 18.dp
private val INTERACTIVE_ICON_BOTTOM = 15.dp
private val ICON_HIT_HEIGHT = 64.dp
private const val COVERED = 0.18f
private const val SETTLE_MS = 100L
private const val OVERDRAG_FACTOR = 0.15f
private const val OVERDRAG_STRETCH_Y = 0.045f
private const val OVERDRAG_SQUASH_X = 0.02f
