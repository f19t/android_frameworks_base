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

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon as ComposeIcon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.animation.Expandable
import com.android.compose.animation.rememberExpandableController
import com.android.settingslib.volume.shared.model.AudioStreamModel
import com.android.systemui.brightness.domain.model.GammaBrightness
import com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel
import com.android.systemui.brightness.ui.viewmodel.Drag
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.ext.controlcenter.ControlCenter
import com.android.systemui.ext.controlcenter.ControlCenterViewModel
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.qs.footer.ui.viewmodel.FooterActionsViewModel
import com.android.systemui.qs.panels.ui.compose.TileListener
import com.android.systemui.qs.panels.ui.compose.infinitegrid.SmallTileContent
import com.android.systemui.qs.panels.ui.viewmodel.IconProvider
import com.android.systemui.qs.panels.ui.viewmodel.TileViewModel
import com.android.systemui.qs.panels.ui.viewmodel.toIconProvider
import com.android.systemui.qs.panels.ui.viewmodel.toUiState
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.qs.ui.viewmodel.QuickSettingsContainerViewModel
import com.android.systemui.res.R
import com.android.systemui.util.policy.PolicyRestriction
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 把系统快捷设置的数据接到 [ControlCenterLayout] 上，由系统的快捷设置界面调用。 */
@Composable
fun ControlCenterContent(
    viewModel: ControlCenterViewModel,
    containerViewModel: QuickSettingsContainerViewModel,
    footerViewModel: FooterActionsViewModel,
    showBrightness: Boolean,
    progress: () -> Float,
    listening: () -> Boolean,
) {
    val tiles = containerViewModel.tileGridViewModel.tileViewModels
    TileListener(tiles, listening)
    val (primary, others) = remember(tiles) { splitTiles(tiles) { it.spec.spec } }
    val primarySlots = remember(primary) { primary.map { SystemTile(it) } }
    val context = LocalContext.current
    // 没有时钟应用时，点“闹钟”什么也打不开
    val hasAlarmApp = remember {
        context.packageManager.resolveActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS), 0) != null
    }
    // 当前用不了的磁贴（没有 SIM、没有钱包等）不占位置，能用时自动回来，编辑页里仍然看得到
    val allSlots = remember(others) { others.map { SystemTile(it) } }
    val otherSlots =
        allSlots.filter { slot ->
            key(slot) { slot.state().available } && (hasAlarmApp || slot.spec != "alarm")
        }
    // 编辑页要标出哪些被隐藏了
    val hiddenTiles = (allSlots - otherSlots.toSet()).map { it.spec }.toSet()
    SideEffect { viewModel.hiddenTiles = hiddenTiles }

    val clock by viewModel.clock.collectAsStateWithLifecycle(remember { viewModel.readClock() })
    val media by viewModel.media.collectAsStateWithLifecycle(null)
    val volume by viewModel.volume.collectAsStateWithLifecycle(null)
    val ringer by viewModel.ringer.collectAsStateWithLifecycle(Ringer.Ring)
    val devices by viewModel.connectedDevices.collectAsStateWithLifecycle(0)
    val activeDeviceName by viewModel.activeDeviceName.collectAsStateWithLifecycle(null)
    val settings by footerViewModel.settings.collectAsStateWithLifecycle(null)

    val pods by viewModel.podsClient.pods.collectAsStateWithLifecycle()

    // 长按展开滑块时让出位置，只留模糊的背景
    val visibility by
        animateFloatAsState(
            if (viewModel.isSliderExpanded) 0f else 1f,
            ExtMotion.fade(),
            label = "control_center_visibility",
        )

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        ControlCenterLayout(
            modifier =
                Modifier.graphicsLayer {
                    alpha = visibility
                    scaleX = 0.94f + 0.06f * visibility
                    scaleY = scaleX
                },
            progress = progress,
            listening = listening,
            time = clock.time,
            date = clock.date,
            onEdit = { containerViewModel.editModeViewModel.startEditing() },
            settingsButton = { modifier ->
                val glass = ExtColors.current.glass
                val view = LocalView.current
                Expandable(
                    controller = rememberExpandableController(color = { glass }, CircleShape),
                    modifier = modifier,
                    useModifierBasedImplementation = true,
                    defaultMinSize = false,
                ) { expandable ->
                    Box(
                        Modifier.fillMaxSize().clip(CircleShape).clickable(role = Role.Button) {
                            ExtHaptics.click(view)
                            settings?.onClick?.invoke(expandable)
                        }
                    ) {
                        SettingsIcon()
                    }
                }
            },
            primaryTiles = primarySlots,
            tiles = otherSlots,
            media = media,
            brightness =
                if (showBrightness) {
                    brightnessSlider(
                        viewModel = containerViewModel.brightnessSliderViewModel,
                        onLongPress = viewModel::expandBrightness,
                    )
                } else {
                    null
                },
            volume = volumeSlider(viewModel, volume, 0f, onLongPress = viewModel::expandVolume),
            connectedDevices = devices,
            activeDeviceName = activeDeviceName,
            activePodsName = pods?.takeIf { it.isActive }?.name,
            onDevices = viewModel::openDevices,
            ringer = ringer,
            onRinger = viewModel::setRinger,
        )
    }
}

/**
 * 点空白处退出控制中心。
 *
 * 加在滚动容器上，按钮和卡片会先消费按下的事件，轮不到这里。滑动、长按和多指都不算点击。
 */
internal fun Modifier.closeControlCenterOnTap(
    canClose: () -> Boolean,
    onClose: () -> Unit,
): Modifier =
    if (!ControlCenter.enabled) this
    else
        pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.singleOrNull() ?: return@awaitEachGesture
                    if (
                        change.id != down.id ||
                            change.isConsumed ||
                            change.uptimeMillis - down.uptimeMillis >
                                viewConfiguration.longPressTimeoutMillis ||
                            (change.position - down.position).getDistance() >
                                viewConfiguration.touchSlop
                    ) {
                        return@awaitEachGesture
                    }
                    if (change.changedToUp()) {
                        change.consume()
                        if (canClose()) onClose()
                        return@awaitEachGesture
                    }
                }
            }
        }

/** 卡片里点不动的地方，点了也不退出控制中心。 */
internal fun Modifier.blockTaps(): Modifier =
    pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } }

/** @param initialLevel 还没有读到音量时先显示的值 */
internal fun volumeSlider(
    viewModel: ControlCenterViewModel,
    volume: AudioStreamModel?,
    initialLevel: Float,
    onLongPress: ((Rect, Float) -> Unit)?,
) =
    SliderUi(
        value = volume?.let { ControlCenterViewModel.toLevel(it) } ?: initialLevel,
        onChange = { level -> volume?.let { viewModel.setVolume(level, it) } },
        onFinished = { level -> volume?.let { viewModel.setVolume(level, it) } },
        steps = volume?.let { (it.maxVolume - it.minVolume - 1).coerceAtLeast(0) } ?: 0,
        onLongPress = onLongPress,
    )

@Composable
internal fun brightnessSlider(
    viewModel: BrightnessSliderViewModel,
    onLongPress: ((Rect, Float) -> Unit)?,
): SliderUi? {
    val current = viewModel.currentBrightness
    // 还没有读到亮度
    if (current == BrightnessSliderViewModel.initialValue) return null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val restriction by
        viewModel.policyRestriction.collectAsStateWithLifecycle(PolicyRestriction.NoRestriction)
    val overridden by viewModel.brightnessOverriddenByWindow.collectAsStateWithLifecycle()
    val min = viewModel.minBrightness.value
    val range = (viewModel.maxBrightness.value - min).coerceAtLeast(1)
    fun toGamma(level: Float) = GammaBrightness(min + (level * range).roundToInt())

    val restricted = restriction as? PolicyRestriction.Restricted
    return SliderUi(
        value = (current.value - min).toFloat() / range,
        onChange = { scope.launch { viewModel.onDrag(Drag.Dragging(toGamma(it))) } },
        onFinished = {
            scope.launch { viewModel.onDrag(Drag.Stopped(toGamma(it))) }
            viewModel.emitBrightnessTouchForFalsing()
        },
        onBlocked =
            when {
                restricted != null -> {
                    { viewModel.showPolicyRestrictionDialog(restricted) }
                }
                overridden -> {
                    {
                        viewModel.showToast(
                            context,
                            com.android.internal.R.string.brightness_unable_adjust_msg,
                        )
                    }
                }
                else -> null
            },
        onLongPress = onLongPress,
    )
}

/** 系统的一个快捷设置磁贴。 */
private class SystemTile(private val tile: TileViewModel) : TileSlot {
    val spec: String
        get() = tile.spec.spec

    @Composable
    override fun state(): TileUi {
        val state by tile.state.collectAsStateWithLifecycle(tile.currentState)
        val resources = LocalResources.current
        return remember(state, resources) {
            val ui = state.toUiState(resources)
            val label = tileLabel(spec, ui.label, resources)
            TileUi(
                label = label,
                secondary = ui.secondaryLabel,
                active = ui.visualState == android.service.quicksettings.Tile.STATE_ACTIVE,
                available = ui.handlesMainClick,
                description =
                    if (label == ui.label) {
                        ui.accessibilityUiState.contentDescription
                    } else {
                        label
                    },
                stateDescription = ui.accessibilityUiState.stateDescription,
                toggleable = ui.isToggleable,
                dualTarget = ui.handlesToggleClick,
                hasSettings = ui.handlesSettingsClick,
            )
        }
    }

    @Composable
    override fun Icon(tint: Color, size: Dp) {
        val customIcon = remember(tile.spec.spec) { tileIconRes(tile.spec.spec) }
        if (customIcon != null) {
            ComposeIcon(
                painterResource(customIcon),
                contentDescription = null,
                modifier = Modifier.size(size),
                tint = tint,
            )
        } else {
            val state by tile.state.collectAsStateWithLifecycle(tile.currentState)
            val provider = remember(state) { state.toIconProvider() }
            SmallTileContent(
                iconProvider = { loadIcon(provider) },
                color = tint,
                size = { size },
            )
        }
    }

    @Composable
    override fun Container(
        color: () -> Color,
        shape: Shape,
        modifier: Modifier,
        content: @Composable (TileActions) -> Unit,
    ) {
        Expandable(
            expandable = tile.expandable,
            controller = rememberExpandableController(color = color, shape = shape),
            modifier = modifier,
            useModifierBasedImplementation = true,
            defaultMinSize = false,
        ) { expandable ->
            content(
                remember(tile, expandable) {
                    TileActions(
                        onClick = { tile.mainClick(expandable) },
                        onToggle = { tile.toggleClick() },
                        onLongClick = { tile.settingsClick(expandable) },
                    )
                }
            )
        }
    }
}

private fun Context.loadIcon(provider: IconProvider): Icon {
    val icon = provider.icon ?: return Icon.Resource(R.drawable.ic_error_outline, null)
    return if (icon is QSTileImpl.ResourceIcon) {
        Icon.Resource(icon.resId, null)
    } else {
        Icon.Loaded(icon.getDrawable(this), null)
    }
}
