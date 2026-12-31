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

package com.android.systemui.ext.volume

import android.media.AudioManager
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.children
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.theme.PlatformTheme
import com.android.internal.policy.SystemBarUtils
import com.android.systemui.Flags
import com.android.systemui.common.ui.compose.Icon
import com.android.systemui.ext.volume.ui.RingerOption
import com.android.systemui.ext.volume.ui.ToolButton
import com.android.systemui.ext.volume.ui.VolumeBar
import com.android.systemui.ext.volume.ui.VolumeSliderUi
import com.android.systemui.res.R
import com.android.systemui.volume.Events
import com.android.systemui.volume.dialog.appvolume.ui.viewmodel.VolumeDialogAppVolumeButtonViewModel
import com.android.systemui.volume.dialog.captions.ui.viewmodel.VolumeDialogCaptionsButtonViewModel
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialogScope
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogVisibilityInteractor
import com.android.systemui.volume.dialog.ringer.ui.viewmodel.RingerButtonViewModel
import com.android.systemui.volume.dialog.ringer.ui.viewmodel.RingerDrawerState
import com.android.systemui.volume.dialog.ringer.ui.viewmodel.RingerViewModelState
import com.android.systemui.volume.dialog.ringer.ui.viewmodel.VolumeDialogRingerDrawerViewModel
import com.android.systemui.volume.dialog.settings.ui.viewmodel.VolumeDialogSettingsButtonViewModel
import com.android.systemui.volume.dialog.sliders.dagger.VolumeDialogSliderComponent
import com.android.systemui.volume.dialog.sliders.ui.viewmodel.VolumeDialogSlidersViewModel
import com.android.systemui.volume.dialog.ui.binder.ViewBinder
import com.android.systemui.volume.dialog.ui.viewmodel.VolumeDialogViewModel
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 用自己的界面代替音量条里的全部内容。
 *
 * 窗口、显示和隐藏的动画、超时、音量的读写都还是系统的，这里只换掉看得见的部分。
 */
@VolumeDialogScope
class VolumeBarBinder
@Inject
constructor(
    private val dialogViewModel: VolumeDialogViewModel,
    private val visibilityInteractor: VolumeDialogVisibilityInteractor,
    private val slidersViewModel: VolumeDialogSlidersViewModel,
    private val ringerViewModel: VolumeDialogRingerDrawerViewModel,
    private val settingsViewModel: VolumeDialogSettingsButtonViewModel,
    private val appVolumeViewModel: VolumeDialogAppVolumeButtonViewModel,
    private val captionsViewModel: VolumeDialogCaptionsButtonViewModel,
) : ViewBinder {

    override fun CoroutineScope.bind(view: View) {
        val root = view as ConstraintLayout
        val replaced = root.children.map { it to it.visibility }.toList()
        replaced.forEach { (child, _) -> child.visibility = View.GONE }
        val margin = root.resources.getDimensionPixelSize(R.dimen.volume_dialog_window_margin)
        val content =
            ComposeView(root.context).apply {
                setContent { PlatformTheme { this@VolumeBarBinder.Content() } }
            }
        root.addView(
            content,
            ConstraintLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                .apply {
                    topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                    bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                    // 音量条改到左侧时，系统把整个窗口设成从右到左，这里跟着变
                    endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                    // 横屏时不超出屏幕，由界面自己缩短滑块
                    constrainedHeight = true
                    marginEnd = margin
                    marginStart = margin
                    // 上下都让出状态栏的高度，横屏时按钮不会顶到屏幕边缘
                    val inset = SystemBarUtils.getStatusBarHeight(root.context)
                    topMargin = inset
                    bottomMargin = inset
                },
        )
        launch {
            try {
                dialogViewModel.addTouchableBounds(content)
            } finally {
                // 同一个窗口会反复显示，下次显示时开关可能已经关闭
                root.removeView(content)
                replaced.forEach { (child, visibility) -> child.visibility = visibility }
            }
        }
    }

    @Composable
    private fun Content() {
        val sliders by slidersViewModel.sliders.collectAsStateWithLifecycle(null)
        val main = sliders?.sliderComponent ?: return
        val ringer by ringerViewModel.ringerViewModel.collectAsStateWithLifecycle()
        val available = ringer as? RingerViewModelState.Available
        VolumeBar(
            ringerOptions =
                available
                    ?.uiModel
                    ?.availableButtons
                    ?.map { it.toOption() }
                    ?.sortedBy { RINGER_ORDER.indexOf(it.mode) } ?: emptyList(),
            currentRinger = available?.uiModel?.selectedButton?.toOption(),
            ringerExpanded = available?.uiModel?.drawerState is RingerDrawerState.Open,
            onRingerClick = { option ->
                val current = available?.uiModel?.selectedButton?.ringerMode
                available
                    ?.uiModel
                    ?.availableButtons
                    ?.firstOrNull { it.ringerMode.value == option.mode }
                    ?.let {
                        // 收起时点一下只展开，展开后点其他方式才切换
                        ringerViewModel.onRingerButtonClicked(
                            it.ringerMode,
                            isSelectedButton = it.ringerMode == current,
                        )
                    }
            },
            slider = slider(main),
            floatingSliders =
                sliders?.floatingSliderComponent?.map { slider(it) }?.filterNotNull()
                    ?: emptyList(),
            tools = tools(),
            onTouch = dialogViewModel::resetDialogTimeout,
            // 与点音量条外面一样
            onTouchBlank = {
                visibilityInteractor.dismissDialog(Events.DISMISS_REASON_TOUCH_OUTSIDE)
            },
        )
    }

    @Composable
    private fun slider(component: VolumeDialogSliderComponent): VolumeSliderUi? {
        val viewModel = component.sliderViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle(null)
        val model = state ?: return null
        val start = model.valueRange.start
        val range = (model.valueRange.endInclusive - start).coerceAtLeast(1f)
        return VolumeSliderUi(
            label = model.label,
            value = (model.value - start) / range,
            enabled = !model.isDisabled,
            steps = (range.roundToInt() - 1).coerceAtLeast(0),
            onChange = { viewModel.setStreamVolume(start + it * range, fromUser = true) },
            onFinished = {
                viewModel.onSliderChangeFinished(start + it * range)
                viewModel.onSliderDragFinished()
            },
            icon = { tint, modifier -> Icon(icon = model.icon, tint = tint, modifier = modifier) },
        )
    }

    @Composable
    private fun tools(): List<ToolButton> {
        val showApps by appVolumeViewModel.isVisible.collectAsStateWithLifecycle(false)
        val showSettings by settingsViewModel.isVisible.collectAsStateWithLifecycle(false)
        val showCaptions by captionsViewModel.isVisible.collectAsStateWithLifecycle()
        val captionsOn by captionsViewModel.isEnable.collectAsStateWithLifecycle()
        return listOfNotNull(
            if (Flags.captionsToggleInVolumeDialogV1() && showCaptions) {
                ToolButton(
                    R.string.ext_volume_captions,
                    if (captionsOn) R.drawable.ic_volume_odi_captions
                    else R.drawable.ic_volume_odi_captions_disabled,
                    captionsViewModel::onButtonClicked,
                )
            } else {
                null
            },
            if (showApps) {
                ToolButton(R.string.ext_volume_apps, R.drawable.ic_ext_apps) {
                    appVolumeViewModel.onButtonClicked()
                    Events.writeEvent(Events.EVENT_SETTINGS_CLICK)
                }
            } else {
                null
            },
            if (showSettings) {
                ToolButton(
                    R.string.ext_volume_more,
                    R.drawable.ic_ext_levels,
                    settingsViewModel::onButtonClicked,
                )
            } else {
                null
            },
        )
    }

    private companion object {
        /** 与控制中心的铃声卡片顺序一致。 */
        val RINGER_ORDER =
            listOf(
                AudioManager.RINGER_MODE_NORMAL,
                AudioManager.RINGER_MODE_VIBRATE,
                AudioManager.RINGER_MODE_SILENT,
            )
    }

    private fun RingerButtonViewModel.toOption(): RingerOption {
        val muted = imageResId == R.drawable.ic_notifications_off
        return when (ringerMode.value) {
            AudioManager.RINGER_MODE_VIBRATE ->
                RingerOption(
                    ringerMode.value,
                    R.drawable.ic_ext_vibrate,
                    R.string.ext_volume_vibrate,
                )
            AudioManager.RINGER_MODE_SILENT ->
                RingerOption(
                    ringerMode.value,
                    R.drawable.ic_ext_belloff,
                    R.string.ext_volume_silent,
                )
            else ->
                RingerOption(
                    ringerMode.value,
                    // 铃声音量为 0 时，系统也显示静音图标
                    if (muted) R.drawable.ic_ext_belloff else R.drawable.ic_ext_bell,
                    if (muted) R.string.ext_volume_silent else R.string.ext_volume_ring,
                )
        }
    }
}
