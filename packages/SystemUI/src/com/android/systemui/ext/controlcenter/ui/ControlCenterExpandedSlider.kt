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
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel
import com.android.systemui.ext.controlcenter.ControlCenterDisplayModes
import com.android.systemui.ext.controlcenter.ControlCenterViewModel
import com.android.systemui.ext.pods.PodsMode
import com.android.systemui.ext.ui.EXPANDED_DRAG_HEIGHT
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.ext.ui.InteractiveVerticalSlider
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.res.R
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 长按亮度滑块展开后的内容：大滑块，下面是自动亮度、夜间光效和深色主题。 */
@Composable
internal fun ExpandedBrightness(
    origin: Rect,
    initialLevel: Float,
    viewModelFactory: BrightnessSliderViewModel.Factory,
    displayModes: ControlCenterDisplayModes,
    onExpandedChange: (Boolean) -> Unit,
    onOpenSettings: (Intent) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    // 切换深色主题时面板可能重建，这里不能依赖面板里的那一份
    val viewModel = remember { viewModelFactory.create(supportsMirroring = false) }
    LaunchedEffect(viewModel) { viewModel.activate() }
    val slider =
        brightnessSlider(viewModel, onLongPress = null)
            ?: SliderUi(initialLevel, onChange = {}, onFinished = {})
    val nightLight by displayModes.nightLight.collectAsStateWithLifecycle(false)
    val powerSave by displayModes.isPowerSave.collectAsStateWithLifecycle(false)
    val dark = isSystemInDarkTheme()

    ExpandedSlider(
        origin = origin,
        slider = slider,
        label = stringResource(R.string.ext_cc_brightness),
        onExpandedChange = onExpandedChange,
        onDismiss = onDismiss,
        icon = { tint, progress -> DynamicSunIcon(tint, progress) },
        header = {
            DynamicSunIcon(ExtColors.current.text, { slider.value }, size = HEADER_ICON)
        },
    ) {
        if (displayModes.isAutoBrightnessAvailable) {
            ExpandedOption(
                icon = R.drawable.ic_ext_sun_auto,
                label = stringResource(R.string.ext_cc_auto_brightness),
                checked = viewModel.autoMode,
                // 系统的切换方法自带触感，不再重复
                onClick = { viewModel.onIconClick() },
                onLongClick = { onOpenSettings(Intent(Settings.ACTION_DISPLAY_SETTINGS)) },
            )
        }
        if (displayModes.isNightLightAvailable) {
            ExpandedOption(
                icon = R.drawable.ic_ext_tile_night,
                label = stringResource(R.string.quick_settings_night_display_label),
                checked = nightLight,
                onClick = {
                    ExtHaptics.toggle(view, !nightLight)
                    displayModes.setNightLight(!nightLight)
                },
                onLongClick = { onOpenSettings(Intent(Settings.ACTION_NIGHT_DISPLAY_SETTINGS)) },
            )
        }
        ExpandedOption(
            icon = R.drawable.ic_ext_tile_dark,
            label = stringResource(R.string.quick_settings_ui_mode_night_label),
            checked = dark,
            enabled = !powerSave,
            onClick = {
                ExtHaptics.toggle(view, !dark)
                displayModes.setDarkTheme(!dark)
            },
            onLongClick = { onOpenSettings(Intent(Settings.ACTION_DARK_THEME_SETTINGS)) },
        )
    }
}

/**
 * 长按音量滑块展开后的内容：大滑块，下面是静音、音频输出和全部音量。
 *
 * 用 AirPods 播放时，前两个换成聆听模式和对话感知。
 */
@Composable
internal fun ExpandedVolume(
    origin: Rect,
    initialLevel: Float,
    viewModel: ControlCenterViewModel,
    onExpandedChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    val podsClient = viewModel.podsClient
    val volume by viewModel.volume.collectAsStateWithLifecycle(null)
    val muted = volume?.isMuted == true
    val connectedPods by podsClient.pods.collectAsStateWithLifecycle()
    val pods = connectedPods?.takeIf { it.isActive }
    val canSwitchMode = pods?.isReady == true && pods.hasModes
    var choosingMode by remember { mutableStateOf(false) }

    // 之前没连上控制通道时，打开这里再试一次
    LaunchedEffect(Unit) { podsClient.retry() }
    LaunchedEffect(canSwitchMode) { if (!canSwitchMode) choosingMode = false }

    val slider = volumeSlider(viewModel, volume, initialLevel, onLongPress = null)
    ExpandedSlider(
        origin = origin,
        slider = slider,
        label = stringResource(R.string.ext_cc_volume),
        onExpandedChange = onExpandedChange,
        onDismiss = onDismiss,
        icon = { tint, progress -> VolumeIcon(tint, progress() <= 0f, onPods = pods != null) },
        header = {
            if (pods != null) {
                PodsHeader(pods)
            } else {
                VolumeIcon(ExtColors.current.text, slider.value <= 0f, size = HEADER_ICON)
            }
        },
        showPanel = choosingMode && canSwitchMode,
        onHidePanel = { choosingMode = false },
        panel = { open ->
            if (pods != null) {
                ListeningModes(
                    selected = pods.mode,
                    strength = pods.adaptiveStrength ?: DEFAULT_STRENGTH,
                    open = open,
                    onSelect = podsClient::setMode,
                    onStrength = podsClient::setAdaptiveStrength,
                )
            }
        },
    ) {
        val hasModes = pods?.hasModes == true
        if (pods != null && hasModes) {
            val mode = pods.mode
            ExpandedOption(
                icon = (mode ?: PodsMode.ADAPTIVE).icon,
                label = stringResource(R.string.ext_pods_listening_mode),
                status = mode?.let { stringResource(it.label) }.orEmpty(),
                active = canSwitchMode,
                enabled = canSwitchMode,
                onClick = {
                    ExtHaptics.click(view)
                    choosingMode = true
                },
            )
        } else {
            ExpandedOption(
                icon = R.drawable.ic_ext_vol_mute,
                label = stringResource(R.string.ext_cc_silent),
                checked = muted,
                onClick = {
                    ExtHaptics.toggle(view, !muted)
                    viewModel.setMediaMuted(!muted)
                },
            )
        }
        if (pods != null && hasModes && pods.hasConversationAwareness) {
            val on = pods.conversationAwareness == true
            ExpandedOption(
                icon = R.drawable.ic_ext_talk,
                label = stringResource(R.string.ext_pods_conversation),
                status =
                    when (pods.conversationAwareness) {
                        true -> stringResource(R.string.ext_pods_on)
                        false -> stringResource(R.string.ext_pods_off)
                        null -> ""
                    },
                checked = on,
                enabled = pods.isReady,
                onClick = {
                    ExtHaptics.toggle(view, !on)
                    podsClient.setConversationAwareness(!on)
                },
            )
        } else {
            ExpandedOption(
                icon = R.drawable.ic_ext_speaker,
                label = stringResource(R.string.ext_cc_audio_output),
                onClick = {
                    ExtHaptics.click(view)
                    onDismiss()
                    viewModel.openDevices()
                },
            )
        }
        ExpandedOption(
            icon = R.drawable.ic_ext_levels,
            label = stringResource(R.string.ext_cc_all_volumes),
            onClick = {
                ExtHaptics.click(view)
                onDismiss()
                viewModel.openVolumePanel()
            },
        )
    }
}

/**
 * 从控制中心里的滑块原位放大到屏幕中间，收起时缩回原处。
 *
 * 底下的控制中心由 [onExpandedChange] 通知淡出，只留模糊的背景，所以这里不再加遮罩。
 *
 * 滑块和按钮的位置与 [header] 的内容无关，切换输出设备时不移动。横屏放不下时不显示 [header]。
 *
 * @param origin 原来的滑块在屏幕上的位置。
 * @param icon 原来的滑块里的图标，放大时淡出，换成百分比。
 * @param panel 盖住按钮的一条选择，参数是它的展开程度。点空白处先收起它。
 */
@Composable
private fun ExpandedSlider(
    origin: Rect,
    slider: SliderUi,
    label: String,
    onExpandedChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    icon: @Composable (tint: Color, progress: () -> Float) -> Unit,
    header: @Composable () -> Unit,
    showPanel: Boolean = false,
    onHidePanel: () -> Unit = {},
    panel: @Composable (open: () -> Float) -> Unit = {},
    options: @Composable RowScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentShowPanel by rememberUpdatedState(showPanel)
    val currentOnHidePanel by rememberUpdatedState(onHidePanel)
    val currentOnExpandedChange by rememberUpdatedState(onExpandedChange)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val expansion = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    // 弹窗不一定从屏幕左上角开始，换算位置时要减去
    var windowOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(Unit) {
        currentOnExpandedChange(true)
        if (ValueAnimator.areAnimatorsEnabled()) {
            expansion.animateTo(1f, ExtMotion.open())
        } else {
            expansion.snapTo(1f)
        }
    }

    fun close() {
        if (closing) return
        closing = true
        currentOnExpandedChange(false)
        scope.launch {
            if (ValueAnimator.areAnimatorsEnabled()) expansion.animateTo(0f, ExtMotion.close())
            currentOnDismiss()
        }
    }
    fun back() = if (currentShowPanel) currentOnHidePanel() else close()
    BackHandler { back() }

    val panelOpen =
        animateFloatAsState(
            if (showPanel) 1f else 0f,
            if (showPanel) ExtMotion.open() else ExtMotion.close(),
            label = "expanded_panel",
        )

    val insets = WindowInsets.safeDrawing
    Layout(
        content = {
            InteractiveVerticalSlider(
                value = slider.value,
                label = label,
                onChange = slider.onChange,
                onFinished = slider.onFinished,
                onBlocked = slider.onBlocked,
                steps = slider.steps,
                radius = EXPANDED_RADIUS,
            ) { tint, _, progress ->
                Box(contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier.graphicsLayer {
                            alpha = (1f - expansion.value * 2.5f).coerceIn(0f, 1f)
                        }
                    ) {
                        icon(tint, progress)
                    }
                    Percent(
                        tint,
                        progress,
                        Modifier.padding(bottom = PERCENT_PADDING).graphicsLayer {
                            alpha = contentAlpha(expansion.value)
                        },
                    )
                }
            }
            Box(Modifier.graphicsLayer { alpha = contentAlpha(expansion.value) }) { header() }
            Row(
                Modifier.graphicsLayer {
                    alpha =
                        contentAlpha(expansion.value) *
                            (1f - panelOpen.value * 2f).coerceIn(0f, 1f)
                    translationY = -OPTIONS_RISE.toPx() * (1f - expansion.value)
                },
                horizontalArrangement = spacedBy(ControlCenterDimens.Gap),
                content = options,
            )
            Box(Modifier.graphicsLayer { alpha = contentAlpha(expansion.value) }) {
                panel { panelOpen.value }
            }
        },
        modifier =
            Modifier.fillMaxSize()
                .semantics { paneTitle = label }
                .onGloballyPositioned { windowOffset = it.positionOnScreen() }
                .pointerInput(Unit) { detectTapGestures { back() } },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = Constraints(maxWidth = width)
        val head = measurables[1].measure(loose)
        val row = measurables[2].measure(loose)

        val margin = EXPANDED_MARGIN.roundToPx()
        val bar =
            measurables[3].measure(Constraints(maxWidth = (width - margin * 2).coerceAtLeast(0)))

        val top = insets.getTop(this) + margin
        val bottom = height - insets.getBottom(this) - margin
        // 始终按最高的内容留位置，实际内容变少时滑块不移动
        val headSpace = HEADER_SPACE.roundToPx() + HEADER_LINES.roundToPx()
        val rowSpace =
            OPTIONS_GAP.roundToPx() + OPTIONS_HEIGHT.roundToPx() + OPTIONS_LINES.roundToPx()
        val minHeight = EXPANDED_MIN_HEIGHT.roundToPx()
        val showHead = bottom - top - rowSpace - headSpace >= minHeight
        val room = bottom - top - rowSpace - if (showHead) headSpace else 0
        // 横屏放不下时缩短滑块，保证下面的按钮看得到
        val targetHeight = room.coerceIn(minHeight, EXPANDED_DRAG_HEIGHT.roundToPx())
        val targetWidth = EXPANDED_WIDTH.roundToPx()
        val spare = ((room - targetHeight) * ABOVE_CENTER).roundToInt().coerceAtLeast(0)
        val targetTop = top + spare + if (showHead) headSpace else 0
        // 只有图标时离滑块远一些，有名称和电量时近一些
        val headGap =
            if (head.height > HEADER_ICON.roundToPx()) HEADER_MIN_GAP else HEADER_ICON_GAP
        val targetLeft = (width - targetWidth) / 2

        val start = origin.translate(-windowOffset)
        val t = expansion.value
        fun mix(from: Float, to: Int) = (from + (to - from) * t).roundToInt()
        val large =
            measurables[0].measure(
                Constraints.fixed(
                    mix(start.width, targetWidth).coerceAtLeast(1),
                    mix(start.height, targetHeight).coerceAtLeast(1),
                )
            )
        layout(width, height) {
            if (showHead) {
                head.place((width - head.width) / 2, targetTop - headGap.roundToPx() - head.height)
            }
            val rowTop = targetTop + targetHeight + OPTIONS_GAP.roundToPx()
            // 完全盖住后不再放置，避免读屏软件读到，也不会误触
            if (panelOpen.value < 0.5f) row.place((width - row.width) / 2, rowTop)
            if (panelOpen.value > 0f) bar.place((width - bar.width) / 2, rowTop)
            large.place(mix(start.left, targetLeft), mix(start.top, targetTop))
        }
    }
}

@Composable
private fun Percent(tint: Color, progress: () -> Float, modifier: Modifier) {
    val percent by remember { derivedStateOf { (progress() * 100).roundToInt() } }
    Text(
        formatPercent(percent / 100f),
        modifier,
        color = tint,
        maxLines = 1,
        softWrap = false,
        style =
            TextStyle(
                fontSize = 19.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
    )
}

/** 滑块放大到三成以后，百分比和按钮才开始出现。 */
private fun contentAlpha(expansion: Float): Float = ((expansion - 0.3f) / 0.7f).coerceIn(0f, 1f)

/**
 * @param checked 为空时是普通按钮，不是开关。
 * @param status 名称下面的当前状态，为空时没有这一行。
 * @param active 是否用主色。
 */
@Composable
private fun ExpandedOption(
    icon: Int,
    label: String,
    onClick: () -> Unit,
    checked: Boolean? = null,
    status: String? = null,
    active: Boolean = checked == true,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val background by
        animateColorAsState(
            if (active) colors.accent else colors.glass,
            ExtMotion.fade(),
            label = "expanded_option",
        )
    Column(
        // 点在按钮旁边不当作点空白
        Modifier.width(EXPANDED_OPTION_WIDTH)
            .blockTaps()
            .alpha(if (enabled) 1f else OPTION_DISABLED_ALPHA),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = spacedBy(6.dp),
    ) {
        Box(
            Modifier.extPressScale(enabled)
                .size(ControlCenterDimens.TileCircle)
                .clip(CircleShape)
                .background(background)
                .combinedClickable(
                    enabled = enabled,
                    role = if (checked == null) Role.Button else Role.Switch,
                    onLongClick =
                        onLongClick?.let {
                            {
                                ExtHaptics.longPress(view)
                                it()
                            }
                        },
                    onClick = onClick,
                )
                .semantics { if (checked != null) toggleableState = ToggleableState(checked) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = label,
                Modifier.size(ControlCenterDimens.TileIcon),
                tint = if (active) Color.White else colors.text,
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            OptionText(label, FontWeight.Medium)
            if (status != null) OptionText(status, FontWeight.Normal)
        }
    }
}

@Composable
private fun OptionText(text: String, weight: FontWeight) {
    Text(
        text,
        Modifier.fixedLine(17.sp),
        color = ExtColors.current.text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = weight),
    )
}

private val EXPANDED_WIDTH = 136.dp
private val EXPANDED_MIN_HEIGHT = 120.dp
/** 两端半圆。放大过程中宽度较小时会自动按宽度的一半。 */
private val EXPANDED_RADIUS = 68.dp
private val EXPANDED_MARGIN = 16.dp
/** 滑块自己在底部留了 15，合起来是 26。 */
private val PERCENT_PADDING = 11.dp
private val HEADER_ICON = 44.dp
private val HEADER_ICON_GAP = 60.dp
private val HEADER_MIN_GAP = 46.dp
/** 滑块上方留给图标、名称和电量的高度，包括间距。文字的部分随字号变化，单独算。 */
private val HEADER_SPACE = 110.dp
private val HEADER_LINES = 42.sp
private val OPTIONS_GAP = 44.dp
/** 圆形按钮、间距和两行文字。 */
private val OPTIONS_HEIGHT = 70.dp
private val OPTIONS_LINES = 34.sp
private val OPTIONS_RISE = 16.dp
internal val EXPANDED_OPTION_WIDTH = 88.dp
private const val OPTION_DISABLED_ALPHA = 0.4f
/** 多余的高度分给上方的比例，略小于一半，整体偏上。 */
private const val ABOVE_CENTER = 0.4f
private const val DEFAULT_STRENGTH = 0.5f
