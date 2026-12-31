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
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import com.android.systemui.ext.ui.EXPANDED_DRAG_HEIGHT
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.ext.ui.InteractiveVerticalSlider
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.res.R
import java.text.NumberFormat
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

/** 长按音量滑块展开后的内容：大滑块，下面是静音、音频输出和全部音量。 */
@Composable
internal fun ExpandedVolume(
    origin: Rect,
    initialLevel: Float,
    viewModel: ControlCenterViewModel,
    onExpandedChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    val volume by viewModel.volume.collectAsStateWithLifecycle(null)
    val muted = volume?.isMuted == true

    ExpandedSlider(
        origin = origin,
        slider = volumeSlider(viewModel, volume, initialLevel, onLongPress = null),
        label = stringResource(R.string.ext_cc_volume),
        onExpandedChange = onExpandedChange,
        onDismiss = onDismiss,
        icon = { tint, progress -> VolumeIcon(tint, progress() <= 0f) },
    ) {
        ExpandedOption(
            icon = R.drawable.ic_ext_vol_mute,
            label = stringResource(R.string.ext_cc_silent),
            checked = muted,
            onClick = {
                ExtHaptics.toggle(view, !muted)
                viewModel.setMediaMuted(!muted)
            },
        )
        ExpandedOption(
            icon = R.drawable.ic_ext_speaker,
            label = stringResource(R.string.ext_cc_audio_output),
            onClick = {
                ExtHaptics.click(view)
                onDismiss()
                viewModel.openDevices()
            },
        )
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
 * @param origin 原来的滑块在屏幕上的位置。
 */
@Composable
private fun ExpandedSlider(
    origin: Rect,
    slider: SliderUi,
    label: String,
    onExpandedChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    icon: @Composable (tint: Color, progress: () -> Float) -> Unit,
    options: @Composable RowScope.() -> Unit,
) {
    val colors = ExtColors.current
    val scope = rememberCoroutineScope()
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
    BackHandler { close() }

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
                icon(tint, progress)
            }
            Text(
                NumberFormat.getPercentInstance().format(slider.value),
                Modifier.graphicsLayer { alpha = contentAlpha(expansion.value) },
                color = colors.text,
                maxLines = 1,
                style =
                    TextStyle(
                        fontSize = 19.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
            )
            Row(
                Modifier.graphicsLayer {
                    alpha = contentAlpha(expansion.value)
                    translationY = -OPTIONS_RISE.toPx() * (1f - expansion.value)
                },
                horizontalArrangement = spacedBy(ControlCenterDimens.Gap),
                content = options,
            )
        },
        modifier =
            Modifier.fillMaxSize()
                .semantics { paneTitle = label }
                .onGloballyPositioned { windowOffset = it.positionOnScreen() }
                .pointerInput(Unit) { detectTapGestures { close() } },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = Constraints(maxWidth = width)
        val percent = measurables[1].measure(loose)
        val row = measurables[2].measure(loose)

        val margin = EXPANDED_MARGIN.roundToPx()
        val top = insets.getTop(this) + margin
        val bottom = height - insets.getBottom(this) - margin
        val others =
            percent.height + PERCENT_GAP.roundToPx() + OPTIONS_GAP.roundToPx() + row.height
        // 横屏放不下时缩短滑块，保证下面的按钮看得到
        val targetHeight =
            minOf(EXPANDED_DRAG_HEIGHT.roundToPx(), bottom - top - others)
                .coerceAtLeast(EXPANDED_MIN_HEIGHT.roundToPx())
        val targetWidth = EXPANDED_WIDTH.roundToPx()
        val percentTop = (top + (bottom - top - others - targetHeight) / 2).coerceAtLeast(0)
        val targetTop = percentTop + percent.height + PERCENT_GAP.roundToPx()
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
            percent.place((width - percent.width) / 2, percentTop)
            row.place(
                (width - row.width) / 2,
                targetTop + targetHeight + OPTIONS_GAP.roundToPx(),
            )
            large.place(mix(start.left, targetLeft), mix(start.top, targetTop))
        }
    }
}

/** 滑块放大到三成以后，百分比和按钮才开始出现。 */
private fun contentAlpha(expansion: Float): Float = ((expansion - 0.3f) / 0.7f).coerceIn(0f, 1f)

/** @param checked 为空时是普通按钮，不是开关。 */
@Composable
private fun ExpandedOption(
    icon: Int,
    label: String,
    onClick: () -> Unit,
    checked: Boolean? = null,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val active = checked == true
    val background by
        animateColorAsState(
            if (active) colors.accent else colors.glass,
            ExtMotion.fade(),
            label = "expanded_option",
        )
    Column(
        // 点在按钮旁边不当作点空白
        Modifier.width(OPTION_WIDTH).blockTaps().alpha(if (enabled) 1f else OPTION_DISABLED_ALPHA),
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
        Text(
            label,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style =
                TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
        )
    }
}

private val EXPANDED_WIDTH = 128.dp
private val EXPANDED_MIN_HEIGHT = 120.dp
private val EXPANDED_RADIUS = 44.dp
private val EXPANDED_MARGIN = 16.dp
private val PERCENT_GAP = 16.dp
private val OPTIONS_GAP = 28.dp
private val OPTIONS_RISE = 16.dp
private val OPTION_WIDTH = 88.dp
private const val OPTION_DISABLED_ALPHA = 0.4f
