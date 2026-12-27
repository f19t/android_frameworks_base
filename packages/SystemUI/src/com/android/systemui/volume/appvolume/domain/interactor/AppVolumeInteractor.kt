/*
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

package com.android.systemui.volume.appvolume.domain.interactor

import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.IAudioService
import android.os.RemoteException
import android.util.Log
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.ext.ExtFeatureSettings
import com.android.systemui.utils.coroutines.flow.conflatedCallbackFlow
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** 一个正在播放声音的应用，[volume] 的范围是 0 到 1。 */
data class ActiveAppVolume(val uid: Int, val volume: Float)

/** 提供分应用音量的开关状态和正在播放的应用列表。 */
@OptIn(ExperimentalCoroutinesApi::class)
@SysUISingleton
class AppVolumeInteractor
@Inject
constructor(
    private val audioManager: AudioManager,
    private val audioService: IAudioService,
    @Background private val backgroundContext: CoroutineContext,
    extFeatureSettings: ExtFeatureSettings,
) {

    val isFeatureEnabled: Flow<Boolean> =
        extFeatureSettings.isEnabled(ExtFeatureSettings.KEY_APP_VOLUME)

    private val playbackChanges: Flow<Unit> = conflatedCallbackFlow {
        val callback =
            object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                    trySend(Unit)
                }
            }
        audioManager.registerAudioPlaybackCallback(callback, null)
        trySend(Unit)
        awaitClose { audioManager.unregisterAudioPlaybackCallback(callback) }
    }

    /** 功能关闭时始终为空列表，此时不注册播放监听。 */
    val activeAppVolumes: Flow<List<ActiveAppVolume>> =
        isFeatureEnabled
            .flatMapLatest { isEnabled ->
                if (isEnabled) {
                    playbackChanges.map { loadActiveAppVolumes() }
                } else {
                    flowOf(emptyList<ActiveAppVolume>())
                }
            }
            .distinctUntilChanged()
            .flowOn(backgroundContext)

    /** 会发起 binder 调用，应在后台线程执行。 */
    fun setAppVolume(uid: Int, volume: Float) {
        try {
            audioService.setAppVolume(uid, volume)
        } catch (e: RemoteException) {
            Log.e(TAG, "Failed to set volume of uid $uid", e)
        }
    }

    private fun loadActiveAppVolumes(): List<ActiveAppVolume> =
        try {
            audioService.appVolumes.map { ActiveAppVolume(it.uid, it.volume) }
        } catch (e: RemoteException) {
            Log.e(TAG, "Failed to load app volumes", e)
            emptyList()
        }

    private companion object {
        const val TAG = "AppVolumeInteractor"
    }
}
