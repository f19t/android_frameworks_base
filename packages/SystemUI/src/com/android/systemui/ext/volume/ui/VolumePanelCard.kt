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

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.animation.Expandable
import com.android.systemui.common.ui.compose.Icon
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import com.android.systemui.statusbar.phone.ComponentSystemUIDialog
import com.android.systemui.statusbar.phone.EdgeToEdgeDialogDelegate
import com.android.systemui.statusbar.phone.SystemUIDialog
import com.android.systemui.statusbar.phone.SystemUIDialogFactory
import com.android.systemui.statusbar.phone.create
import com.android.systemui.volume.appvolume.ui.viewmodel.AppVolumePanelViewModel
import com.android.systemui.volume.panel.component.mediaoutput.ui.composable.MediaOutputComponent
import com.android.systemui.volume.panel.component.mediaoutput.ui.viewmodel.DeviceIconViewModel
import com.android.systemui.volume.panel.component.mediaoutput.ui.viewmodel.MediaOutputViewModel
import com.android.systemui.volume.panel.component.volume.slider.ui.viewmodel.SliderState
import com.android.systemui.volume.panel.component.volume.slider.ui.viewmodel.SliderViewModel
import com.android.systemui.volume.panel.component.volume.ui.composable.VolumeSlidersComponent
import com.android.systemui.volume.panel.ui.composable.ComposeVolumePanelUiComponent
import com.android.systemui.volume.panel.ui.composable.VolumePanelComposeScope
import com.android.systemui.volume.panel.ui.viewmodel.ComponentState
import com.android.systemui.volume.panel.ui.viewmodel.VolumePanelViewModel
import kotlin.math.roundToInt

/** 创建放 [BottomCard] 的弹窗。系统的底部弹窗贴着屏幕边缘并自带底色，这里不能用。 */
fun SystemUIDialogFactory.createCardDialog(
    content: @Composable (SystemUIDialog) -> Unit
): ComponentSystemUIDialog =
    create(
        theme = R.style.Theme_SystemUI_BottomSheet,
        refreshBackgroundOnThemeChange = false,
        dialogDelegate = EdgeToEdgeDialogDelegate(),
        content = content,
    )

/** 音量面板：各类音量，以及系统面板里原有的输出设备、降噪、空间音频和字幕。 */
@Composable
fun VolumePanelCard(viewModel: VolumePanelViewModel, activityStarter: ActivityStarter) {
    val state by viewModel.volumePanelState.collectAsStateWithLifecycle()
    val components by viewModel.componentsLayout.collectAsStateWithLifecycle()
    val layout = components ?: return
    val scope = VolumePanelComposeScope(state, false)

    BottomCard(stringResource(R.string.ext_volume_title), viewModel::dismissPanel) {
        Column(
            Modifier.padding(top = 18.dp, bottom = 24.dp)
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = spacedBy(20.dp),
        ) {
            layout.contentComponents.forEach { item ->
                val component = item.component
                if (component is VolumeSlidersComponent) {
                    val sliders by component.viewModel.sliderViewModels.collectAsStateWithLifecycle()
                    Column(verticalArrangement = spacedBy(16.dp)) {
                        sliders.forEach { key(it) { StreamRow(it) } }
                    }
                } else {
                    PanelComponent(item, scope, Modifier.fillMaxWidth())
                }
            }
            layout.headerComponents.forEach { PanelComponent(it, scope, Modifier.fillMaxWidth()) }
            val footer = layout.footerComponents.filter { it.isVisible }
            if (footer.isNotEmpty()) {
                Row(horizontalArrangement = spacedBy(12.dp)) {
                    footer.forEach { PanelComponent(it, scope, Modifier.weight(1f)) }
                }
            }
        }
        CardButtons(
            secondary = stringResource(R.string.ext_volume_settings),
            onSecondary = {
                activityStarter.startActivityDismissingKeyguard(
                    /* intent = */ Intent(Settings.ACTION_SOUND_SETTINGS),
                    /* onlyProvisioned = */ false,
                    /* dismissShade = */ true,
                    /* disallowEnterPictureInPictureWhileLaunching = */ false,
                    /* callback = */ { viewModel.dismissPanel() },
                    /* flags = */ Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                    /* animationController = */ null,
                    /* userHandle = */ null,
                )
            },
            primary = stringResource(R.string.ext_volume_done),
            onPrimary = viewModel::dismissPanel,
        )
    }
}

/** 系统自带的组件，只把颜色换成我们的。 */
@Composable
private fun PanelComponent(
    item: ComponentState,
    scope: VolumePanelComposeScope,
    modifier: Modifier,
) {
    if (!item.isVisible) return
    val component = item.component
    if (component is MediaOutputComponent) {
        ExtMediaOutputRow(component.viewModel, modifier)
        return
    }
    if (component !is ComposeVolumePanelUiComponent) return
    val colors = ExtColors.current
    MaterialTheme(
        colorScheme =
            MaterialTheme.colorScheme.copy(
                primary = colors.accent,
                onPrimary = Color.White,
                surface = colors.fill,
                surfaceContainer = colors.fill,
                surfaceContainerHigh = colors.fill,
                surfaceContainerHighest = colors.fillPressed,
                onSurface = colors.text,
                onSurfaceVariant = colors.textSecondary,
            )
    ) {
        with(component) { scope.Content(modifier) }
    }
}

@Composable
private fun ExtMediaOutputRow(viewModel: MediaOutputViewModel, modifier: Modifier = Modifier) {
    val connectedDevice by viewModel.connectedDeviceViewModel.collectAsStateWithLifecycle()
    val deviceIcon by viewModel.deviceIconViewModel.collectAsStateWithLifecycle()
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    val clickLabel = stringResource(R.string.volume_panel_enter_media_output_settings)
    val colors = ExtColors.current

    Expandable(
        color = colors.fill,
        shape = RoundedCornerShape(18.dp),
        modifier =
            modifier
                .alpha(if (enabled) 1f else 0.4f)
                .semantics {
                    role = Role.Button
                    liveRegion = LiveRegionMode.Polite
                    if (enabled) {
                        this.onClick(label = clickLabel) {
                            viewModel.onBarClick(null)
                            true
                        }
                    }
                },
        useModifierBasedImplementation = true,
        defaultMinSize = false,
        onClick =
            if (enabled) {
                { expandable -> viewModel.onBarClick(expandable) }
            } else {
                null
            },
        onClickLabel = clickLabel,
    ) { _ ->
        Row(
            Modifier.fillMaxWidth()
                .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
            horizontalArrangement = spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            connectedDevice?.let { device ->
                Column(Modifier.weight(1f), verticalArrangement = spacedBy(2.dp)) {
                    Text(
                        text = device.label.toString(),
                        modifier = Modifier.basicMarquee(),
                        color = colors.textSecondary,
                        maxLines = 1,
                        style =
                            TextStyle(
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                fontWeight = FontWeight.Normal,
                            ),
                    )
                    device.deviceName?.let { name ->
                        Text(
                            text = name.toString(),
                            modifier = Modifier.basicMarquee(),
                            color = colors.text,
                            maxLines = 1,
                            style =
                                TextStyle(
                                    fontSize = 15.sp,
                                    lineHeight = 20.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                        )
                    }
                }
            } ?: Box(Modifier.weight(1f))
            deviceIcon?.let { iconVm ->
                val isPlaying = iconVm is DeviceIconViewModel.IsPlaying
                Box(
                    Modifier.size(40.dp)
                        .clip(CircleShape)
                        .background(if (isPlaying) colors.accent else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        icon = iconVm.icon,
                        tint = if (isPlaying) Color.White else colors.accent,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamRow(viewModel: SliderViewModel) {
    val state by viewModel.slider.collectAsStateWithLifecycle()
    if (state is SliderState.Empty) return
    val start = state.valueRange.start
    val range = (state.valueRange.endInclusive - start).takeIf { it > 0f } ?: 1f
    LevelRow(
        label = state.label,
        value = (state.value - start) / range,
        enabled = state.isEnabled,
        message = state.disabledMessage,
        // 通话、闹钟等最低档不是 0，仍会响，不能写成 0%；真正静音时系统会给出状态说明
        valueText =
            if (start > 0f && state.value <= start && state.a11yStateDescription == null) {
                stringResource(R.string.ext_volume_lowest)
            } else {
                null
            },
        steps = (range.roundToInt() - 1).coerceAtLeast(0),
        description = state.a11yContentDescription.ifEmpty { state.label },
        onChange = { viewModel.onValueChanged(state, start + it * range) },
        onFinished = { viewModel.onValueChangeFinished() },
    ) {
        val label = state.label
        val action =
            state.a11yClickDescription
                ?: stringResource(
                    if (state.value <= start) R.string.ext_volume_unmute
                    else R.string.ext_volume_mute
                )
        Box(
            // 点图标静音，点击区域比图标大，但不改变布局
            Modifier.size(26.dp).then(
                if (state.isMutable && state.isEnabled) {
                    Modifier.clip(CircleShape)
                        .clickable(onClickLabel = action, role = Role.Button) {
                            viewModel.toggleMuted(state)
                        }
                        .semantics { contentDescription = "$label, $action" }
                } else {
                    Modifier
                }
            )
        ) {
            state.icon?.let {
                Icon(icon = it, tint = ExtColors.current.text, modifier = Modifier.size(26.dp))
            }
        }
    }
}

/** 应用音量面板，每个正在播放的应用一行。 */
@Composable
fun AppVolumeCard(viewModel: AppVolumePanelViewModel) {
    val sliders by viewModel.sliders.collectAsStateWithLifecycle()
    BottomCard(stringResource(R.string.ext_volume_apps), viewModel::onDoneClicked) {
        Column(
            Modifier.padding(top = 18.dp, bottom = 24.dp)
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = spacedBy(16.dp),
        ) {
            sliders.forEach { state ->
                key(state.uid) {
                    LevelRow(
                        label = state.label,
                        value = state.value,
                        onChange = { viewModel.onValueChanged(state, it) },
                        onFinished = {},
                    ) {
                        Icon(
                            icon = state.appIcon,
                            tint = Color.Unspecified,
                            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)),
                        )
                    }
                }
            }
            if (sliders.isEmpty()) {
                Text(
                    stringResource(R.string.ext_volume_apps_empty),
                    Modifier.fillMaxWidth().align(Alignment.CenterHorizontally),
                    color = ExtColors.current.textSecondary,
                    fontSize = 15.sp,
                    lineHeight = 23.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
        CardButtons(
            secondary = stringResource(R.string.ext_volume_settings),
            onSecondary = viewModel::onSettingsClicked,
            primary = stringResource(R.string.ext_volume_done),
            onPrimary = viewModel::onDoneClicked,
        )
    }
}
