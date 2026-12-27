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

package com.android.systemui.ext.media

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.media.controls.domain.pipeline.MediaDataManager
import com.android.systemui.media.controls.shared.model.MediaAction
import com.android.systemui.media.controls.shared.model.MediaData
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.util.time.SystemClock
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 当前的媒体。数据来自系统的媒体控件，与通知面板里的播放卡片同一个来源。
 *
 * 媒体控件只在有变化时通知，不会补发已有的内容，所以开机时就要开始监听，不能等功能打开。
 */
@SysUISingleton
class ExtMediaSource
@Inject
constructor(
    @Application private val context: Context,
    @Background private val backgroundDispatcher: CoroutineDispatcher,
    private val mediaDataManager: MediaDataManager,
    private val activityStarter: ActivityStarter,
    private val systemClock: SystemClock,
) : CoreStartable {
    // 只在主线程读写
    private val sessions = LinkedHashMap<String, MediaData>()
    private val data = MutableStateFlow<MediaData?>(null)

    val current: Flow<ExtMedia?> =
        data.map { data -> data?.let { toMedia(it) } }.flowOn(backgroundDispatcher)

    override fun start() {
        mediaDataManager.addListener(
            object : MediaDataManager.Listener {
                override fun onMediaDataLoaded(
                    key: String,
                    oldKey: String?,
                    data: MediaData,
                    immediately: Boolean,
                ) {
                    if (oldKey != null && oldKey != key) sessions.remove(oldKey)
                    sessions[key] = data
                    update()
                }

                override fun onMediaDataRemoved(key: String, userInitiated: Boolean) {
                    sessions.remove(key)
                    update()
                }
            }
        )
    }

    /** 优先正在播放的，其次是暂停但还能继续的。 */
    private fun update() {
        data.value =
            sessions.values.lastOrNull { it.active && it.isPlaying == true }
                ?: sessions.values.lastOrNull {
                    it.active && !it.resumption && it.token != null
                }
    }

    private fun toMedia(data: MediaData): ExtMedia {
        val buttons = data.semanticActions
        val controller = data.token?.let { MediaController(context, it) }
        return ExtMedia(
            packageName = data.packageName,
            uid = data.appUid,
            title = data.song?.toString()?.ifBlank { null } ?: data.app.orEmpty(),
            subtitle = data.artist?.toString()?.ifBlank { null } ?: data.app,
            artwork = artwork(data),
            isPlaying = data.isPlaying == true,
            onPrevious = buttons?.prevOrCustom.toCallback(),
            onPlayPause = buttons?.playOrPause.toCallback(),
            onNext = buttons?.nextOrCustom.toCallback(),
            onOpen =
                data.clickIntent?.let { intent ->
                    { activityStarter.postStartActivityDismissingKeyguard(intent) }
                },
            playback = {
                withContext(backgroundDispatcher) { controller?.let { readPlayback(it) } }
            },
        )
    }

    private fun MediaAction?.toCallback(): (() -> Unit)? = this?.action?.let { { it.run() } }

    private fun readPlayback(controller: MediaController): ExtPlayback? {
        val state = controller.playbackState ?: return null
        val duration = controller.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        var position = state.position
        if (state.state == PlaybackState.STATE_PLAYING && state.lastPositionUpdateTime > 0L) {
            val elapsed = systemClock.elapsedRealtime() - state.lastPositionUpdateTime
            position += (elapsed * state.playbackSpeed).toLong()
        }
        if (duration > 0L) position = position.coerceAtMost(duration)
        return ExtPlayback(position.coerceAtLeast(0L), duration)
    }

    // 同一首歌会更新很多次，封面只解码一次。多处同时使用时要加锁
    private var artworkIcon: Icon? = null
    private var artworkBitmap: ImageBitmap? = null

    @Synchronized
    private fun artwork(data: MediaData): ImageBitmap? {
        val icon = data.artwork
        if (icon == null) {
            artworkIcon = null
            artworkBitmap = null
            return null
        }
        if (icon !== artworkIcon) {
            artworkBitmap =
                try {
                    icon.loadDrawable(context)?.toArtwork()
                } catch (e: RuntimeException) {
                    // 封面由应用提供，可能损坏
                    Log.w(TAG, "读取封面失败", e)
                    null
                }
            artworkIcon = icon
        }
        return artworkBitmap
    }

    /** 按原比例缩小，视频的封面多半不是正方形，由界面裁剪。 */
    private fun Drawable.toArtwork(): ImageBitmap {
        val shorter = minOf(intrinsicWidth, intrinsicHeight)
        if (shorter <= 0) return toBitmap(ARTWORK_PX, ARTWORK_PX).asImageBitmap()
        val scale = minOf(1f, ARTWORK_PX.toFloat() / shorter)
        val width = (intrinsicWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (intrinsicHeight * scale).roundToInt().coerceAtLeast(1)
        return toBitmap(width, height).asImageBitmap()
    }

    private companion object {
        const val TAG = "ExtMedia"
        const val ARTWORK_PX = 256
    }
}

@Module
interface ExtMediaModule {
    @Binds
    @IntoMap
    @ClassKey(ExtMediaSource::class)
    fun bindExtMediaSource(source: ExtMediaSource): CoreStartable
}
