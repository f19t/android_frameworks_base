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

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.android.systemui.ext.island.IslandColors
import com.android.systemui.ext.island.IslandItem
import com.android.systemui.ext.island.IslandStatusBarSpace
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.res.R
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** 岛的显示状态，由窗口一侧写入，界面读取。 */
@Stable
class IslandUiState {
    /** 当前的活动，第一个占主要位置。 */
    var items by mutableStateOf<List<IslandItem>>(emptyList())
    /** 状态栏当前是否允许显示。 */
    var visible by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    /** 通知面板下拉的程度，下拉时岛跟着淡出。 */
    var shadeExpansion by mutableStateOf(0f)

    /** 胶囊中心的横坐标，对准摄像头开孔；没有开孔时是屏幕中间。 */
    var anchorCenterX by mutableIntStateOf(0)
    /** 胶囊中心的纵坐标。 */
    var anchorCenterY by mutableIntStateOf(0)
    /** 摄像头开孔的宽度，没有时为 0。 */
    var cutoutWidth by mutableIntStateOf(0)
    /** 收起时窗口的高度。窗口比它高，说明已经放大，可以开始展开。 */
    var collapsedWindowHeight by mutableIntStateOf(0)
    /** 窗口现在的实际高度。 */
    var windowHeight by mutableIntStateOf(0)
}

/**
 * 整个岛：胶囊、次要活动的圆点、展开后的卡片。
 *
 * 胶囊和第一张卡片是同一块底，展开时从胶囊的位置和大小连续变成卡片。
 *
 * @param onExpandedChange 用户点开或收起。
 * @param onSettled 动画停下时回调，参数为是否仍在屏幕上、是否展开。
 * @param onPillBounds 收起时可点区域的范围，用于状态栏让位和窗口的触摸区域。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Island(
    state: IslandUiState,
    onExpandedChange: (Boolean) -> Unit,
    onSettled: (onScreen: Boolean, expanded: Boolean) -> Unit,
    onPillBounds: (pill: IntRect, secondary: IntRect?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val show = state.visible && state.items.isNotEmpty()
    // 活动结束后保留最后一次的内容，让退场动画有东西可画
    val last = remember { arrayOf<List<IslandItem>>(emptyList()) }
    if (state.items.isNotEmpty()) last[0] = state.items
    val shown = last[0]
    val primary = shown.firstOrNull() ?: return
    val others = shown.drop(1)

    val density = LocalDensity.current
    val view = LocalView.current
    val windowReady = state.windowHeight > state.collapsedWindowHeight
    val wantExpanded = show && state.expanded && windowReady

    // 点“还有 N 个”后显示全部，收起时复位
    var showAll by remember { mutableStateOf(false) }
    LaunchedEffect(state.expanded) { if (!state.expanded) showAll = false }

    val appear = remember { Animatable(0f) }
    val expand = remember { Animatable(0f) }
    val settled by rememberUpdatedState(onSettled)
    LaunchedEffect(show) {
        appear.animateTo(if (show) 1f else 0f, if (show) ExtMotion.open() else ExtMotion.close())
        settled(show, expand.value > 0f)
    }
    LaunchedEffect(wantExpanded) {
        expand.animateTo(
            if (wantExpanded) 1f else 0f,
            if (wantExpanded) ExtMotion.open() else ExtMotion.close(),
        )
        settled(show, wantExpanded)
    }
    LaunchedEffect(Unit) {
        snapshotFlow { expand.value }
            .distinctUntilChanged()
            .collect { IslandStatusBarSpace.setExpandedProgress(it) }
    }

    val gap =
        with(density) {
            maxOf(IslandDimens.PillGap, state.cutoutWidth.toDp() + CutoutClearance)
        }
    val secondaryAlpha by
        animateFloatAsState(if (others.isEmpty()) 0f else 1f, ExtMotion.fade(), label = "secondary")
    var pillWidth by remember { mutableIntStateOf(0) }
    val animatedPillWidth by animateIntAsState(pillWidth, ExtMotion.open(), label = "pill")

    // 胶囊的范围按最终宽度上报，不跟着动画逐帧变，避免状态栏反复重新布局
    val reportBounds by rememberUpdatedState(onPillBounds)
    val hasSecondary by rememberUpdatedState(others.isNotEmpty())
    LaunchedEffect(Unit) {
        snapshotFlow {
                val h = with(density) { IslandDimens.PillHeight.roundToPx() }
                val left = state.anchorCenterX - pillWidth / 2
                val top = state.anchorCenterY - h / 2
                val pill = IntRect(left, top, left + pillWidth, top + h)
                val secondary =
                    if (hasSecondary) {
                        val x = pill.right + with(density) { IslandDimens.SecondaryGap.roundToPx() }
                        IntRect(x, top, x + h, top + h)
                    } else {
                        null
                    }
                pill to secondary
            }
            .distinctUntilChanged()
            .collect { (pill, secondary) -> if (pill.width > 0) reportBounds(pill, secondary) }
    }

    Box(
        modifier.fillMaxSize().graphicsLayer {
            // 通知面板拉到四成时状态栏就隐藏了，岛要赶在这之前淡出
            alpha = 1f - (state.shadeExpansion * 2.5f).coerceIn(0f, 1f)
        }
    ) {
        if (state.expanded) {
            // 点卡片以外的地方收起
            Box(
                Modifier.fillMaxSize()
                    .clickable(remember { MutableInteractionSource() }, indication = null) {
                        ExtHaptics.thresholdCancel(view)
                        onExpandedChange(false)
                    }
            )
        }
        Layout(
            content = {
                PrimarySurface(
                    item = primary,
                    gap = gap,
                    expand = { expand.value },
                    pillWidth = { animatedPillWidth },
                    onPillWidth = { pillWidth = it },
                    onClick = {
                        ExtHaptics.thresholdConfirm(view)
                        onExpandedChange(true)
                    },
                    onOpen = {
                        ExtHaptics.click(view)
                        primary.onOpen?.invoke()
                        onExpandedChange(false)
                    },
                    canOpen = primary.onOpen != null,
                    cutoutCenterY =
                        if (state.cutoutWidth > 0) {
                            with(density) { state.anchorCenterY.toDp() } - IslandDimens.CardTop
                        } else {
                            null
                        },
                    expanded = state.expanded,
                    onDismiss = {
                        ExtHaptics.thresholdCancel(view)
                        onExpandedChange(false)
                    },
                )
                Box(
                    Modifier.extPressScale(others.isNotEmpty() && !state.expanded)
                        .graphicsLayer {
                            alpha = secondaryAlpha * (1f - expand.value * 3f).coerceIn(0f, 1f)
                        }
                        .clip(CircleShape)
                        .background(IslandColors.Surface)
                        .clickable(enabled = others.isNotEmpty() && !state.expanded) {
                            ExtHaptics.thresholdConfirm(view)
                            onExpandedChange(true)
                        }
                ) {
                    others.firstOrNull()?.let { SecondaryContent(it) }
                }
                if (others.isNotEmpty()) {
                    // 活动多或横屏放不下时可以上下滑动
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(IslandDimens.CardGap),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val limit = if (showAll) others.size else MAX_CARDS - 1
                        others.take(limit).forEachIndexed { index, item ->
                            Box(
                                Modifier.fillMaxWidth()
                                    .extPressScale(state.expanded && item.onOpen != null)
                                    .graphicsLayer {
                                        val start = 0.25f + index * 0.13f
                                        val p = ((expand.value - start) / (1f - start)).coerceIn(0f, 1f)
                                        alpha = p
                                        translationY = -24.dp.toPx() * (1f - p)
                                    }
                                    .clip(RoundedCornerShape(IslandDimens.CardRadius))
                                    .background(IslandColors.Surface)
                                    .combinedClickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        enabled =
                                            state.expanded &&
                                                (item.onOpen != null ||
                                                    (item.onOpenFreeform != null &&
                                                        com.android.wm.shell.ext.freeform
                                                            .ExtFreeformBridge.isEnabled())),
                                        onClick = {
                                            if (item.onOpen != null) {
                                                ExtHaptics.click(view)
                                                item.onOpen.invoke()
                                                onExpandedChange(false)
                                            }
                                        },
                                        onLongClick =
                                            if (item.onOpenFreeform != null &&
                                                com.android.wm.shell.ext.freeform.ExtFreeformBridge
                                                    .isEnabled()
                                            ) {
                                                {
                                                    ExtHaptics.longPress(view)
                                                    item.onOpenFreeform.invoke()
                                                    onExpandedChange(false)
                                                }
                                            } else {
                                                null
                                            },
                                    )
                            ) {
                                if (expand.value > 0f || wantExpanded) CardContent(item, running = wantExpanded)
                            }
                        }
                        val hidden = others.size - limit
                        if (hidden > 0) {
                            MoreButton(
                                hidden,
                                enabled = state.expanded,
                                modifier =
                                    Modifier.graphicsLayer {
                                        alpha = ((expand.value - 0.5f) / 0.5f).coerceIn(0f, 1f)
                                    },
                            ) {
                                ExtHaptics.click(view)
                                showAll = true
                            }
                        }
                    }
                }
            },
            modifier =
                Modifier.fillMaxSize().graphicsLayer {
                    // 从摄像头开孔的位置长出来
                    val a = appear.value
                    alpha = a.coerceIn(0f, 1f)
                    scaleX = lerp(0.4f, 1f, a)
                    scaleY = lerp(0.6f, 1f, a)
                    transformOrigin =
                        TransformOrigin(
                            if (size.width > 0f) state.anchorCenterX / size.width else 0.5f,
                            if (size.height > 0f) state.anchorCenterY / size.height else 0f,
                        )
                },
        ) { measurables, constraints ->
            val p = expand.value
            val margin = IslandDimens.CardMargin.roundToPx()
            val cardWidth =
                (constraints.maxWidth - margin * 2).coerceAtMost(MaxCardWidth.roundToPx())
            val loose = Constraints(maxWidth = cardWidth)
            val main = measurables[0].measure(loose)
            val pillHeight = IslandDimens.PillHeight.roundToPx()
            val secondary = measurables[1].measure(Constraints())
            val restTop =
                IslandDimens.CardTop.roundToPx() + main.height + IslandDimens.CardGap.roundToPx()
            val rest =
                measurables
                    .getOrNull(2)
                    ?.measure(
                        Constraints(
                            minWidth = cardWidth,
                            maxWidth = cardWidth,
                            maxHeight =
                                (constraints.maxHeight - restTop - BottomInset.roundToPx())
                                    .coerceAtLeast(0),
                        )
                    )

            layout(constraints.maxWidth, constraints.maxHeight) {
                val pillTop = state.anchorCenterY - pillHeight / 2
                val cardTop = IslandDimens.CardTop.roundToPx()
                val screenCenter = constraints.maxWidth / 2f
                val centerX = lerp(state.anchorCenterX.toFloat(), screenCenter, p)
                val top = lerp(pillTop.toFloat(), cardTop.toFloat(), p).roundToInt()
                if (secondary.width > 0) {
                    secondary.place(
                        state.anchorCenterX + animatedPillWidth / 2 +
                            IslandDimens.SecondaryGap.roundToPx(),
                        pillTop,
                    )
                }
                if (p > 0f) {
                    rest?.place(
                        (screenCenter - cardWidth / 2f).roundToInt(),
                        top + main.height + IslandDimens.CardGap.roundToPx(),
                    )
                }
                main.place((centerX - main.width / 2f).roundToInt(), top)
            }
        }
    }
}

/** 卡片下面的“还有 N 个”，点一下显示其余的活动。 */
@Composable
private fun MoreButton(
    count: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .extPressScale(enabled)
            .clip(CircleShape)
            .background(IslandColors.Surface)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            stringResource(R.string.ext_island_more, count),
            style =
                TextStyle(
                    color = IslandColors.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
        )
    }
}

/**
 * 胶囊和第一张卡片共用的底，大小在两者之间插值。
 *
 * @param cutoutCenterY 展开后，摄像头开孔中心离卡片顶部的距离。没有开孔时为 null。
 */
@Composable
private fun PrimarySurface(
    item: IslandItem,
    gap: Dp,
    expand: () -> Float,
    pillWidth: () -> Int,
    onPillWidth: (Int) -> Unit,
    onClick: () -> Unit,
    onOpen: () -> Unit,
    canOpen: Boolean,
    cutoutCenterY: Dp?,
    expanded: Boolean,
    onDismiss: () -> Unit,
) {
    val description = listOfNotNull(item.title, item.subtitle).joinToString("，")
    val dismiss by rememberUpdatedState(onDismiss)
    val scope = rememberCoroutineScope()
    val dragOffset = remember { Animatable(0f) }
    LaunchedEffect(expanded) {
        if (!expanded) dragOffset.snapTo(0f)
    }
    Layout(
        content = {
            // 收起时的内容
            Box(
                Modifier.graphicsLayer { alpha = (1f - expand() * 3f).coerceIn(0f, 1f) }
            ) {
                Crossfade(item.key, animationSpec = ExtMotion.fade(), label = "pillContent") { key ->
                    // 换成另一个活动时淡入淡出；同一个活动更新内容时直接刷新
                    val shown = remember(key) { mutableStateOf(item) }
                    if (item.key == key) shown.value = item
                    PillContent(
                        shown.value,
                        gap,
                        cutoutCenterY != null,
                        Modifier.layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            if (item.key == key) onPillWidth(placeable.width)
                            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                        },
                    )
                }
            }
            // 展开后的内容，收起时不参与合成
            Box(
                Modifier.fillMaxWidth()
                    .graphicsLayer { alpha = ((expand() - 0.3f) / 0.7f).coerceIn(0f, 1f) }
            ) {
                if (expanded || expand() > 0f) {
                    CardContent(
                        item,
                        running = expanded,
                        cutout = cutoutCenterY?.let { CardCutout(gap, it) },
                    )
                }
            }
        },
        modifier =
            Modifier.extPressScale(!expanded)
                .graphicsLayer {
                    clip = true
                    val dy = dragOffset.value
                    translationY = dy
                    val dragScale = (1f + dy / 900f).coerceIn(0.92f, 1f)
                    scaleX = dragScale
                    scaleY = dragScale
                    val r =
                        lerp(
                            IslandDimens.PillHeight.toPx() / 2,
                            IslandDimens.CardRadius.toPx(),
                            expand().coerceIn(0f, 1f),
                        )
                    shape = RoundedCornerShape(r)
                }
                .background(IslandColors.Surface)
                .semantics { contentDescription = description }
                .clickable(
                    remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    enabled = !expanded || canOpen,
                    onClick = if (expanded) onOpen else onClick,
                )
                .pointerInput(expanded) {
                    // 展开后跟手上下拖：上滑 1:1 并轻缩收起，下滑施加 15% 阻力回弹
                    if (!expanded) return@pointerInput
                    var rawOffset = 0f
                    val velocityTracker = VelocityTracker()
                    detectVerticalDragGestures(
                        onDragStart = {
                            rawOffset = dragOffset.value
                            velocityTracker.resetTracking()
                            scope.launch { dragOffset.stop() }
                        },
                        onVerticalDrag = { change, amount ->
                            rawOffset += amount
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            val visual = if (rawOffset < 0f) rawOffset else rawOffset * OVERDRAG_FACTOR
                            scope.launch { dragOffset.snapTo(visual) }
                        },
                        onDragEnd = {
                            val vy = velocityTracker.calculateVelocity().y
                            val dismissVelocity = DismissVelocity.toPx()
                            val dismissDistance = DismissDistance.toPx()
                            if (vy < -dismissVelocity || rawOffset < -dismissDistance) {
                                dismiss()
                            } else {
                                scope.launch {
                                    dragOffset.animateTo(
                                        0f,
                                        ExtMotion.close(),
                                        initialVelocity = vy,
                                    )
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch { dragOffset.animateTo(0f, ExtMotion.close()) }
                        },
                    )
                },
    ) { measurables, constraints ->
        val p = expand()
        val pill = measurables[0].measure(Constraints())
        val card = measurables[1].measure(Constraints.fixedWidth(constraints.maxWidth))
        val collapsedWidth = pillWidth().takeIf { it > 0 } ?: pill.width
        val width = lerp(collapsedWidth.toFloat(), constraints.maxWidth.toFloat(), p)
        val height =
            lerp(IslandDimens.PillHeight.toPx(), card.height.toFloat(), p)
                .coerceAtLeast(IslandDimens.PillHeight.toPx())
        layout(width.roundToInt(), height.roundToInt()) {
            pill.place(((width - pill.width) / 2f).roundToInt(), 0)
            if (p > 0f) card.place(((width - card.width) / 2f).roundToInt(), 0)
        }
    }
}

private val CutoutClearance = 8.dp
private val MaxCardWidth = 420.dp
private val DismissDistance = 48.dp
private val DismissVelocity = 300.dp
private const val OVERDRAG_FACTOR = 0.15f
/** 展开后离屏幕底部的距离，避开手势条。 */
private val BottomInset = 32.dp
/** 展开时直接显示的卡片数，其余的收在“还有 N 个”里。 */
private const val MAX_CARDS = 3
