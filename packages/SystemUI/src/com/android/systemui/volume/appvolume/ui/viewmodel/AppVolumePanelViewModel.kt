/*
 * Copyright (C) 2026 BlissRoms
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

package com.android.systemui.volume.appvolume.ui.viewmodel

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import com.android.systemui.common.shared.model.ContentDescription
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.common.shared.model.asIcon
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import com.android.systemui.volume.appvolume.domain.interactor.AppVolumeInteractor
import com.android.systemui.volume.panel.component.volume.slider.ui.viewmodel.AppVolumeSliderState
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Models the per-app volume panel: one slider for each app that is currently playing audio. */
class AppVolumePanelViewModel
@AssistedInject
constructor(
    @Assisted private val coroutineScope: CoroutineScope,
    @Assisted private val onDismiss: () -> Unit,
    @Application private val context: Context,
    @Background private val backgroundContext: CoroutineContext,
    private val appVolumeInteractor: AppVolumeInteractor,
    private val activityStarter: ActivityStarter,
    private val hapticsViewModelFactory: SliderHapticsViewModel.Factory,
) {

    private val volumeOnIcon: Icon.Loaded by lazy { loadIcon(R.drawable.ic_volume_media) }
    private val volumeOffIcon: Icon.Loaded by lazy { loadIcon(R.drawable.ic_volume_media_mute) }

    private val volumeOverrides = MutableStateFlow<Map<Int, Float>>(emptyMap())

    private val activeApps: StateFlow<List<AppModel>> =
        appVolumeInteractor.activeAppVolumes
            .map { apps -> apps.mapNotNull { loadApp(it.uid, it.volume) } }
            .flowOn(backgroundContext)
            .stateIn(coroutineScope, SharingStarted.Eagerly, emptyList())

    val sliders: StateFlow<List<AppVolumeSliderState>> =
        combine(activeApps, volumeOverrides) { apps, overrides ->
                apps.map { app -> app.toSliderState(overrides[app.uid] ?: app.volume) }
            }
            .stateIn(coroutineScope, SharingStarted.Eagerly, emptyList())

    init {
        // 面板打开期间功能被关闭时一并关掉面板，避免关闭后又写入音量。
        coroutineScope.launch {
            appVolumeInteractor.isFeatureEnabled.filter { !it }.collect { onDismiss() }
        }
        coroutineScope.launch(backgroundContext) {
            var applied = emptyMap<Int, Float>()
            volumeOverrides.collect { overrides ->
                overrides
                    .filter { (uid, volume) -> applied[uid] != volume }
                    .forEach { (uid, volume) -> appVolumeInteractor.setAppVolume(uid, volume) }
                applied = overrides
            }
        }
    }

    fun onValueChanged(state: AppVolumeSliderState, newValue: Float) {
        volumeOverrides.update { it + (state.uid to newValue) }
    }

    fun getSliderHapticsViewModelFactory(): SliderHapticsViewModel.Factory =
        hapticsViewModelFactory

    fun onSettingsClicked() {
        activityStarter.startActivityDismissingKeyguard(
            /* intent = */ Intent(Settings.ACTION_SOUND_SETTINGS),
            /* onlyProvisioned = */ false,
            /* dismissShade = */ true,
            /* disallowEnterPictureInPictureWhileLaunching = */ false,
            /* callback = */ { onDismiss() },
            /* flags = */ Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            /* animationController = */ null,
            /* userHandle = */ null,
        )
    }

    fun onDoneClicked() {
        onDismiss()
    }

    private fun loadApp(uid: Int, volume: Float): AppModel? {
        val packageManager = context.packageManager
        val user = UserHandle.getUserHandleForUid(uid)
        // 音量按 uid 设置，共享 uid 的几个应用只显示其中一个。
        val packageName = packageManager.getPackagesForUid(uid)?.firstOrNull() ?: return null
        return try {
            val appInfo =
                packageManager.getApplicationInfoAsUser(packageName, /* flags= */ 0, user)
            val label = appInfo.loadLabel(packageManager).toString()
            AppModel(
                uid = uid,
                label = label,
                icon =
                    packageManager
                        .getUserBadgedIcon(packageManager.getApplicationIcon(appInfo), user)
                        .asIcon(ContentDescription.Loaded(label)),
                volume = volume,
            )
        } catch (e: PackageManager.NameNotFoundException) {
            Log.e(TAG, "Failed to load app info for $packageName", e)
            null
        }
    }

    private fun AppModel.toSliderState(value: Float): AppVolumeSliderState =
        AppVolumeSliderState(
            uid = uid,
            appIcon = icon,
            value = value,
            icon = trackIcon(value),
            label = label,
            a11yStateDescription =
                context.getString(R.string.app_volume_panel_percent, (value * 100).roundToInt()),
            a11yContentDescription = label,
        )

    private fun trackIcon(value: Float): Icon.Loaded =
        if (value == 0f) volumeOffIcon else volumeOnIcon

    private fun loadIcon(resId: Int): Icon.Loaded =
        requireNotNull(context.getDrawable(resId)).asIcon(resId = resId)

    private data class AppModel(
        val uid: Int,
        val label: String,
        val icon: Icon.Loaded,
        val volume: Float,
    )

    @AssistedFactory
    interface Factory {
        fun create(
            coroutineScope: CoroutineScope,
            onDismiss: () -> Unit,
        ): AppVolumePanelViewModel
    }

    private companion object {
        const val TAG = "AppVolumePanelViewModel"
    }
}
