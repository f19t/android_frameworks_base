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

package com.android.systemui.ext.controlcenter

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import com.android.settingslib.volume.data.repository.AudioRepository
import com.android.settingslib.volume.domain.interactor.AudioVolumeInteractor
import com.android.settingslib.volume.shared.model.AudioStream
import com.android.settingslib.volume.shared.model.AudioStreamModel
import com.android.settingslib.volume.shared.model.RingerMode
import com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel
import com.android.systemui.broadcast.BroadcastDispatcher
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.ext.controlcenter.ui.ExpandedBrightness
import com.android.systemui.ext.controlcenter.ui.ExpandedVolume
import com.android.systemui.ext.controlcenter.ui.Ringer
import com.android.systemui.ext.controlcenter.ui.createControlCenterDialog
import com.android.systemui.ext.media.ExtMedia
import com.android.systemui.ext.media.ExtMediaSource
import com.android.systemui.ext.pods.PodsClient
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.qs.pipeline.domain.interactor.CurrentTilesInteractor
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.shade.ShadeController
import com.android.systemui.shade.domain.interactor.ShadeBackActionInteractor
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.phone.SystemUIDialog
import com.android.systemui.statusbar.phone.SystemUIDialogFactory
import com.android.systemui.statusbar.policy.BluetoothController
import com.android.systemui.volume.domain.interactor.VolumePanelNavigationInteractor
import com.android.systemui.volume.ui.navigation.VolumeNavigator
import dagger.Lazy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** 控制中心里磁贴和亮度以外的数据，这两样直接用系统快捷设置的。 */
@SysUISingleton
class ControlCenterViewModel
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    private val volumeInteractor: AudioVolumeInteractor,
    private val audioRepository: AudioRepository,
    private val bluetoothController: BluetoothController,
    private val broadcastDispatcher: BroadcastDispatcher,
    private val activityStarter: ActivityStarter,
    private val userTracker: UserTracker,
    private val extDevicesDialogController: ExtDevicesDialogController,
    private val systemUIDialogFactory: SystemUIDialogFactory,
    private val currentTilesInteractor: CurrentTilesInteractor,
    private val volumeNavigator: Lazy<VolumeNavigator>,
    private val volumePanelNavigation: Lazy<VolumePanelNavigationInteractor>,
    private val brightnessViewModelFactory: BrightnessSliderViewModel.Factory,
    private val displayModes: ControlCenterDisplayModes,
    private val statusBarStateController: StatusBarStateController,
    private val shadeController: Lazy<ShadeController>,
    private val shadeBackAction: Lazy<ShadeBackActionInteractor>,
    internal val podsClient: PodsClient,
    mediaSource: ExtMediaSource,
) {
    private val mediaStream = AudioStream(AudioManager.STREAM_MUSIC)
    private var latestMediaPackage: String? = null
    private var latestConnectedCount: Int = 0
    private var sliderDialog: SystemUIDialog? = null

    /** 拖动时会很快产生很多次修改，只保留最新的一次，依次执行，避免先后顺序错乱。 */
    private val requestedVolume = Channel<Int>(Channel.CONFLATED)

    init {
        scope.launch {
            for (volume in requestedVolume) volumeInteractor.setVolume(mediaStream, volume)
        }
        scope.launch { mediaSource.current.collect { latestMediaPackage = it?.packageName } }
    }

    /** 已添加、但因当前不可用而没有显示的磁贴。 */
    internal var hiddenTiles by mutableStateOf(emptySet<String>())

    /** 有滑块长按展开时，控制中心的其他内容淡出，只留背景。 */
    internal var isSliderExpanded by mutableStateOf(false)
        private set

    val media: Flow<ExtMedia?> = mediaSource.current

    val volume: Flow<AudioStreamModel> = volumeInteractor.getAudioStream(mediaStream)

    val ringer: Flow<Ringer> =
        volumeInteractor.ringerMode.map { mode ->
            when (mode.value) {
                AudioManager.RINGER_MODE_SILENT -> Ringer.Silent
                AudioManager.RINGER_MODE_VIBRATE -> Ringer.Vibrate
                else -> Ringer.Ring
            }
        }

    /** 已连接的蓝牙设备数量。 */
    val connectedDevices: Flow<Int> =
        callbackFlow {
                val callback =
                    object : BluetoothController.Callback {
                        override fun onBluetoothStateChange(enabled: Boolean) = update()

                        override fun onBluetoothDevicesChanged() = update()

                        private fun update() {
                            val size = bluetoothController.connectedDevices.size
                            latestConnectedCount = size
                            trySend(size)
                        }
                    }
                bluetoothController.addCallback(callback)
                val initial = bluetoothController.connectedDevices.size
                latestConnectedCount = initial
                trySend(initial)
                awaitClose { bluetoothController.removeCallback(callback) }
            }
            .conflate()
            .distinctUntilChanged()

    /** 当前活跃/首个已连接的蓝牙设备名称，用于「我的设备」卡片副标题。 */
    val activeDeviceName: Flow<String?> =
        callbackFlow {
                val callback =
                    object : BluetoothController.Callback {
                        override fun onBluetoothStateChange(enabled: Boolean) = update()

                        override fun onBluetoothDevicesChanged() = update()

                        private fun update() {
                            trySend(readActiveDeviceName())
                        }
                    }
                bluetoothController.addCallback(callback)
                trySend(readActiveDeviceName())
                awaitClose { bluetoothController.removeCallback(callback) }
            }
            .conflate()
            .distinctUntilChanged()

    private fun readActiveDeviceName(): String? {
        if (!bluetoothController.isBluetoothEnabled) return null
        val devices = bluetoothController.connectedDevices
        if (devices.isEmpty()) return null
        return devices.firstOrNull { it.isConnected }?.name ?: devices.first().name
    }

    /** 时间每分钟变化一次，修改时间、时区后也会更新。 */
    val clock: Flow<Clock> =
        broadcastDispatcher
            .broadcastFlow(
                IntentFilter().apply {
                    addAction(Intent.ACTION_TIME_TICK)
                    addAction(Intent.ACTION_TIME_CHANGED)
                    addAction(Intent.ACTION_TIMEZONE_CHANGED)
                }
            )
            .onStart { emit(Unit) }
            .map { readClock() }

    fun readClock(): Clock {
        val now = Date()
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val is24Hour = DateFormat.is24HourFormat(context, userTracker.userId)
        // 12 小时制不显示上午下午，与状态栏一致
        val time =
            DateFormat.getBestDateTimePattern(locale, if (is24Hour) "Hm" else "hm")
                .filterNot { it == 'a' || it == 'B' || it == 'b' }
                .trim()
        val date = DateFormat.getBestDateTimePattern(locale, "MMMdEEE")
        return Clock(
            SimpleDateFormat(time, locale).format(now),
            SimpleDateFormat(date, locale).format(now),
        )
    }

    /** @param level 从 0 到 1 */
    fun setVolume(level: Float, stream: AudioStreamModel) {
        requestedVolume.trySend(toVolume(level, stream))
    }

    fun setMediaMuted(muted: Boolean) {
        scope.launch { volumeInteractor.setMuted(mediaStream, muted) }
    }

    fun setRinger(ringer: Ringer) {
        val mode =
            when (ringer) {
                Ringer.Ring -> AudioManager.RINGER_MODE_NORMAL
                Ringer.Vibrate -> AudioManager.RINGER_MODE_VIBRATE
                Ringer.Silent -> AudioManager.RINGER_MODE_SILENT
            }
        scope.launch {
            audioRepository.setRingerModeInternal(
                AudioStream(AudioManager.STREAM_RING),
                RingerMode(mode),
            )
        }
    }

    /** 打开包含媒体、通话、铃声等全部音量的面板。 */
    fun openVolumePanel() {
        volumeNavigator.get().openVolumePanel(volumePanelNavigation.get().getVolumePanelRoute())
    }

    fun openDevices() {
        extDevicesDialogController.show(latestMediaPackage, latestConnectedCount)
    }

    /** 点控制中心的空白处：解锁时收起整个面板，锁屏上只收起控制中心。 */
    fun close() {
        if (statusBarStateController.state == StatusBarState.SHADE) {
            shadeController.get().animateCollapseShade()
        } else {
            shadeBackAction.get().animateCollapseQs(false)
        }
    }

    /**
     * 长按亮度滑块。
     *
     * @param origin 滑块在屏幕上的位置，从这里放大
     * @param level 当前亮度，从 0 到 1，展开的第一帧先用它
     */
    internal fun expandBrightness(origin: Rect, level: Float) = showExpandedSlider { dialog ->
        ExpandedBrightness(
            origin = origin,
            initialLevel = level,
            viewModelFactory = brightnessViewModelFactory,
            displayModes = displayModes,
            onExpandedChange = { isSliderExpanded = it },
            onOpenSettings = { intent ->
                dialog.dismiss()
                activityStarter.postStartActivityDismissingKeyguard(
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    0,
                )
            },
            onDismiss = { dialog.dismiss() },
        )
    }

    /** 长按音量滑块，参数同 [expandBrightness]。 */
    internal fun expandVolume(origin: Rect, level: Float) = showExpandedSlider { dialog ->
        ExpandedVolume(
            origin = origin,
            initialLevel = level,
            viewModel = this,
            onExpandedChange = { isSliderExpanded = it },
            onDismiss = { dialog.dismiss() },
        )
    }

    private fun showExpandedSlider(content: @Composable (SystemUIDialog) -> Unit) {
        sliderDialog?.dismiss()
        val dialog =
            systemUIDialogFactory.createControlCenterDialog(
                theme = R.style.Theme_SystemUI_ExtExpandedSlider,
                content = content,
            )
        sliderDialog = dialog
        dialog.setOnDismissListener {
            if (sliderDialog === dialog) {
                sliderDialog = null
                // 按电源键等情况会直接关闭，没有收起动画，也要恢复显示
                isSliderExpanded = false
            }
        }
        dialog.show()
    }

    fun resetTiles() {
        currentTilesInteractor.resetTiles()
    }

    data class Clock(val time: String, val date: String)

    companion object {
        fun toLevel(stream: AudioStreamModel): Float {
            val range = stream.maxVolume - stream.minVolume
            if (range <= 0 || stream.isMuted) return 0f
            return (stream.volume - stream.minVolume).toFloat() / range
        }

        fun toVolume(level: Float, stream: AudioStreamModel): Int =
            stream.minVolume + (level * (stream.maxVolume - stream.minVolume)).roundToInt()
    }
}
