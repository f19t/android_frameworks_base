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

package com.android.systemui.ext.island

import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.android.systemui.activity.data.repository.ActivityManagerRepository
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.ext.media.ExtMedia
import com.android.systemui.ext.media.ExtMediaSource
import com.android.systemui.log.LogBuffer
import com.android.systemui.log.core.Logger
import com.android.systemui.res.R
import com.android.systemui.statusbar.chips.StatusBarChipsLog
import com.android.systemui.util.time.SystemClock
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

/** 正在播放的媒体。暂停一段时间，或者正在看播放界面时不显示。 */
@SysUISingleton
@OptIn(ExperimentalCoroutinesApi::class)
class IslandMediaSource
@Inject
constructor(
    @Background private val backgroundDispatcher: CoroutineDispatcher,
    private val audioManager: AudioManager,
    private val mediaSource: ExtMediaSource,
    private val activityManagerRepository: ActivityManagerRepository,
    private val systemClock: SystemClock,
    @StatusBarChipsLog logBuffer: LogBuffer,
) {
    private val logger = Logger(logBuffer, "ExtIslandMedia")

    val media: Flow<List<IslandItem>> =
        mediaSource.current
            // 先计时再判断是否可见，否则看一眼播放器就会重新计时
            .hideWhilePaused()
            .hideWhileAppVisible()
            .map { media -> media?.let { listOf(toItem(it)) } ?: emptyList() }
            .flowOn(backgroundDispatcher)

    /** 暂停一段时间后收起，避免一直占着状态栏。 */
    private fun Flow<ExtMedia?>.hideWhilePaused(): Flow<ExtMedia?> {
        // 暂停后应用可能还会更新一两次内容，从第一次暂停算起
        var pausedAt = 0L
        return transformLatest { data ->
            if (data == null || data.isPlaying) {
                pausedAt = 0L
                emit(data)
                return@transformLatest
            }
            val now = systemClock.elapsedRealtime()
            if (pausedAt == 0L) pausedAt = now
            val left = pausedAt + PAUSED_VISIBLE_MS - now
            if (left > 0) {
                emit(data)
                delay(left)
            }
            emit(null)
        }
    }

    /** 正在看播放界面时不用显示。 */
    private fun Flow<ExtMedia?>.hideWhileAppVisible(): Flow<ExtMedia?> {
        val source = this
        val visible =
            source
                .map { it?.uid ?: -1 }
                .distinctUntilChanged()
                .flatMapLatest { uid ->
                    if (uid < 0) flowOf(false)
                    else activityManagerRepository.createIsAppVisibleFlow(uid, logger, "ExtIsland")
                }
                .distinctUntilChanged()
        return combine(source, visible) { data, isVisible -> data.takeUnless { isVisible } }
    }

    private fun toItem(media: ExtMedia) =
        IslandItem(
            key = "media:${media.packageName}",
            kind = IslandKind.Media,
            icon = IslandIcon.Symbol(R.drawable.ic_ext_note),
            title = media.title,
            subtitle = media.subtitle,
            media =
                IslandMedia(
                    artwork = media.artwork,
                    isPlaying = media.isPlaying,
                    onExternalDevice = isHeadsetConnected(),
                    onPrevious = media.onPrevious,
                    onPlayPause = media.onPlayPause,
                    onNext = media.onNext,
                    playback = media.playback,
                ),
            onOpen = media.onOpen,
        )

    private fun isHeadsetConnected(): Boolean =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADSET_TYPES }

    private companion object {
        const val PAUSED_VISIBLE_MS = 60_000L
        val HEADSET_TYPES =
            setOf(
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
            )
    }
}
