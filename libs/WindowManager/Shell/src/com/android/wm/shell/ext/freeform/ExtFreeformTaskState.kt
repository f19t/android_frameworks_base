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

package com.android.wm.shell.ext.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.graphics.Rect
import android.view.SurfaceControl

/** 小窗状态机。 */
enum class ExtFreeformMode {
    FULLSCREEN,
    FREEFORM,
    MINI,
    EDGE,
    CLOSED,
}

enum class ExtEdgeSide {
    LEFT,
    RIGHT,
}

/**
 * 单个内屏自研小窗任务的运行时状态。
 */
data class ExtFreeformTaskState(
    var taskInfo: RunningTaskInfo,
    var leash: SurfaceControl,
    var mode: ExtFreeformMode = ExtFreeformMode.FREEFORM,
    /** 任务全屏逻辑排版尺寸（不随视觉缩放改变）。 */
    val logicalBounds: Rect = Rect(),
    /** 是否处于横屏自适应比例。 */
    var isLandscape: Boolean = false,
    /** 当前视觉等比缩放系数。 */
    var scale: Float = 0.66f,
    /** 默认基准缩放系数（75%–130% 相对它计算）。 */
    var baseScale: Float = 0.66f,
    /** 当前 Task leash 左上角屏幕坐标（px）。 */
    var x: Float = 0f,
    var y: Float = 0f,
    /** 从迷你/贴边恢复普通小窗时记住的坐标与缩放。 */
    var savedNormalX: Float = 0f,
    var savedNormalY: Float = 0f,
    var savedNormalScale: Float = 0.66f,
    var edgeSide: ExtEdgeSide = ExtEdgeSide.RIGHT,
    var miniSlot: Int = 0,
    var enteredMiniAtMs: Long = 0L,
    /** IME 避让前记录的 y 与逻辑高度，键盘收起后原样恢复。 */
    var imeSavedY: Float? = null,
    var imeSavedLogicalHeight: Int? = null,
    var imeSavedLogicalBottom: Int? = null,
    var lastTombstoneState: Int = -1,
) {
    val taskId: Int
        get() = taskInfo.taskId

    val packageName: String?
        get() = taskInfo.topActivity?.packageName ?: taskInfo.baseActivity?.packageName

    val visualWidth: Float
        get() = logicalBounds.width() * scale

    val visualHeight: Float
        get() = logicalBounds.height() * scale

    fun rememberNormalGeometry() {
        savedNormalX = x
        savedNormalY = y
        savedNormalScale = scale
    }
}
