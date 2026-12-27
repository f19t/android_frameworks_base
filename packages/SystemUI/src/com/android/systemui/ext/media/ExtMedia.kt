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

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap

/** 正在播放的一项媒体，按钮为空表示应用不支持。 */
@Immutable
data class ExtMedia(
    val packageName: String,
    val uid: Int,
    val title: String,
    val subtitle: String?,
    val artwork: ImageBitmap?,
    val isPlaying: Boolean,
    val onPrevious: (() -> Unit)?,
    val onPlayPause: (() -> Unit)?,
    val onNext: (() -> Unit)?,
    val onOpen: (() -> Unit)?,
    /** 读取播放进度，会跨进程调用，已经切到后台线程。 */
    val playback: suspend () -> ExtPlayback?,
)

data class ExtPlayback(val positionMs: Long, val durationMs: Long)
