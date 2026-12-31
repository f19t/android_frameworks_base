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

import android.animation.ValueAnimator
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.res.R
import com.android.systemui.statusbar.phone.ComponentSystemUIDialog
import com.android.systemui.statusbar.phone.EdgeToEdgeDialogDelegate
import com.android.systemui.statusbar.phone.SystemUIDialog
import com.android.systemui.statusbar.phone.SystemUIDialogFactory
import com.android.systemui.statusbar.phone.create
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 创建控制中心的全屏弹窗，默认是底部弹窗的样式。保持与 feature/volume-style 解耦，不跨功能包引用。
 */
fun SystemUIDialogFactory.createControlCenterDialog(
    context: Context = this.applicationContext,
    theme: Int = R.style.Theme_SystemUI_BottomSheet,
    content: @Composable (SystemUIDialog) -> Unit
): ComponentSystemUIDialog =
    create(
        context = context,
        theme = theme,
        refreshBackgroundOnThemeChange = false,
        dialogDelegate = EdgeToEdgeDialogDelegate(),
        content = content,
    )

/**
 * 控制中心共用的底部弹窗容器：弹簧滑入/收起、点击遮罩关闭、下拉关闭与向上 15% 阻力回弹。
 *
 * 右上角有开关或状态时标题靠左，没有时居中，与音量面板一致。
 */
@Composable
internal fun ControlCenterBottomSheet(
    title: String,
    onDismiss: () -> Unit,
    trailingHeader: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = ExtColors.current
    val dark = isSystemInDarkTheme()
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val defaultOffsetPx = with(density) { DEFAULT_SHEET_OFFSET.toPx() }
    val dismissDistancePx = with(density) { DISMISS_DRAG_DISTANCE.toPx() }
    val dismissVelocityPx = with(density) { DISMISS_VELOCITY_DP.toPx() }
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
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    val p =
                        (1f - offsetY.value / sheetHeightPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                    alpha = p
                }
                .background(scrimBase)
                .pointerInput(Unit) { detectTapGestures { dismissWithMotion() } }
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
                    .onSizeChanged { if (it.height > 0) sheetHeightPx = it.height.toFloat() }
                    .graphicsLayer { translationY = offsetY.value }
                    .pointerInput(Unit) {
                        val tracker = VelocityTracker()
                        detectVerticalDragGestures(
                            onDragStart = { tracker.resetTracking() },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                tracker.addPosition(change.uptimeMillis, change.position)
                                val current = offsetY.value
                                val next =
                                    if (current + dragAmount < 0f) {
                                        current + dragAmount * UPWARD_RESISTANCE
                                    } else {
                                        current + dragAmount
                                    }
                                scope.launch { offsetY.snapTo(next) }
                            },
                            onDragCancel = {
                                scope.launch { offsetY.animateTo(0f, ExtMotion.close()) }
                            },
                            onDragEnd = {
                                val velocityY = tracker.calculateVelocity().y
                                val shouldDismiss =
                                    velocityY > dismissVelocityPx ||
                                        (velocityY > -dismissVelocityPx &&
                                            offsetY.value > dismissDistancePx)
                                if (shouldDismiss) {
                                    dismissWithMotion(velocityY, fromDrag = true)
                                } else {
                                    scope.launch {
                                        offsetY.animateTo(
                                            targetValue = 0f,
                                            animationSpec = ExtMotion.close(),
                                            initialVelocity = velocityY,
                                        )
                                    }
                                }
                            },
                        )
                    }
                    .clip(SHEET_SHAPE)
                    .background(colors.sheet)
                    .semantics { paneTitle = title }
                    .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 16.dp)
            ) {
                Box(
                    Modifier.align(Alignment.CenterHorizontally)
                        .padding(bottom = 14.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(trackOffColor().copy(alpha = 0.65f))
                )
                Row(
                    Modifier.fillMaxWidth()
                        .padding(
                            start = 10.dp,
                            end = if (trailingHeader == null) 10.dp else 6.dp,
                            bottom = 12.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = spacedBy(10.dp),
                ) {
                    Text(
                        title,
                        Modifier.weight(1f),
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = if (trailingHeader == null) TextAlign.Center else TextAlign.Start,
                        style = TextStyle(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
                    )
                    trailingHeader?.invoke()
                }
                Column(
                    Modifier.weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = spacedBy(4.dp),
                    content = content,
                )
                Row(
                    Modifier.fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, top = 20.dp, bottom = 4.dp),
                    horizontalArrangement = spacedBy(12.dp),
                    content = actions,
                )
            }
        }
    }
}

@Composable
internal fun SheetSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val track by
        animateColorAsState(
            if (checked) colors.accent else trackOffColor(),
            ExtMotion.fade(),
            label = "sheet_switch_track",
        )
    val thumbOffset by
        animateDpAsState(if (checked) 20.dp else 0.dp, ExtMotion.control(), label = "sheet_switch")
    Box(
        modifier
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .size(width = 48.dp, height = 28.dp)
            .clip(CircleShape)
            .background(track)
            .clickable(enabled = enabled, role = Role.Switch) {
                ExtHaptics.toggle(view, !checked)
                onCheckedChange(!checked)
            }
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.offset(x = thumbOffset)
                .size(22.dp)
                .shadow(2.dp, CircleShape)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

@Composable
internal fun SheetOptionRow(
    title: String,
    subtitle: String? = null,
    active: Boolean = false,
    showCheck: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
    icon: @Composable (tint: Color) -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 62.dp)
            .clip(OPTION_SHAPE)
            .background(if (active) colors.fill else Color.Transparent)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clickable(enabled = enabled, role = Role.Button) {
                ExtHaptics.click(view)
                onClick()
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(38.dp)
                .clip(CircleShape)
                .background(if (active) colors.accent else colors.fill),
            contentAlignment = Alignment.Center,
        ) {
            icon(if (active) Color.White else colors.text)
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    subtitle,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                    style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal),
                )
            }
        }
        if (showCheck && active) {
            Icon(
                painterResource(R.drawable.ic_ext_check),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = colors.accentText,
            )
        }
        trailing?.invoke()
    }
}

@Composable
internal fun SheetSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        color = ExtColors.current.textSecondary,
        modifier = modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        style = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
    )
}

@Composable
internal fun SheetActionButton(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    Box(
        modifier
            .extPressScale()
            .height(48.dp)
            .clip(CircleShape)
            .background(if (primary) colors.accent else colors.fill)
            .clickable(role = Role.Button) {
                ExtHaptics.click(view)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (primary) Color.White else colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
        )
    }
}

/** 弹窗内 28dp 胶囊横滑块，对齐 docs/效果图/控制中心.html 的 .slider.flat。 */
@Composable
internal fun SheetFlatSlider(
    value: Float,
    onChange: (Float) -> Unit,
    onFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    onProgressChanged: ((Float) -> Unit)? = null,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val shown = remember { Animatable(value.coerceIn(0f, 1f)) }
    var dragging by remember { mutableStateOf(false) }
    var settling by remember { mutableStateOf(false) }
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnFinished by rememberUpdatedState(onFinished)
    val currentOnProgress by rememberUpdatedState(onProgressChanged)

    LaunchedEffect(value, dragging) {
        if (dragging) {
            settling = true
            return@LaunchedEffect
        }
        if (settling) {
            delay(SETTLE_MS)
            settling = false
        }
        shown.animateTo(value.coerceIn(0f, 1f), ExtMotion.control())
    }

    LaunchedEffect(shown.value) { currentOnProgress?.invoke(shown.value) }

    val trackOff = trackOffColor()
    Box(
        modifier
            .fillMaxWidth()
            .height(28.dp)
            .progressSemantics(shown.value, 0f..1f, steps)
            .semantics {
                setProgress { target ->
                    val next = target.coerceIn(0f, 1f)
                    currentOnChange(next)
                    currentOnFinished(next)
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    val trackW = size.width.toFloat().coerceAtLeast(1f)
                    val initial = (down.position.x / trackW).coerceIn(0f, 1f)
                    var position = initial
                    var hitEdge = position == 0f || position == 1f
                    var lastStep = if (steps > 0) (position * (steps + 1)).roundToInt() else -1
                    dragging = true
                    scope.launch { shown.snapTo(position) }
                    currentOnChange(position)
                    try {
                        horizontalDrag(down.id) { change ->
                            change.consume()
                            val delta = change.positionChange().x / trackW
                            val old = position
                            position = (position + delta).coerceIn(0f, 1f)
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
                    }
                }
            }
            .clip(CircleShape)
            .drawBehind {
                val r = CornerRadius(size.height / 2f)
                drawRoundRect(trackOff, cornerRadius = r)
                val v = shown.value.coerceIn(0f, 1f)
                val fillW = size.height + (size.width - size.height) * v
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - fillW else 0f
                drawRoundRect(colors.accent, Offset(left, 0f), Size(fillW, size.height), r)
                val thumbD = size.height - 6.dp.toPx()
                val thumbX =
                    if (layoutDirection == LayoutDirection.Rtl) {
                        size.width - 3.dp.toPx() - thumbD / 2f - (size.width - size.height) * v
                    } else {
                        3.dp.toPx() + thumbD / 2f + (size.width - size.height) * v
                    }
                drawCircle(Color.White, radius = thumbD / 2f, center = Offset(thumbX, size.height / 2f))
            }
    )
}

@Composable
internal fun trackOffColor(): Color =
    if (isSystemInDarkTheme()) Color(0xFF4B505A) else Color(0xFFC3C8D1)

private val SHEET_SHAPE = RoundedCornerShape(32.dp)
private val OPTION_SHAPE = RoundedCornerShape(18.dp)
private val MAX_WIDTH = 480.dp
private val DEFAULT_SHEET_OFFSET = 320.dp
private val DISMISS_DRAG_DISTANCE = 110.dp
private val DISMISS_VELOCITY_DP = 300.dp
private const val UPWARD_RESISTANCE = 0.15f
private const val DISABLED_ALPHA = 0.4f
private const val SETTLE_MS = 100L
private val SCRIM_LIGHT = Color(0x6B0A0C12)
private val SCRIM_DARK = Color(0x99000000)
