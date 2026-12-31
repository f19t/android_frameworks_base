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

import android.app.PendingIntent
import android.graphics.RectF

/**
 * WM Shell 与 SystemUI 之间的同进程轻量桥接接口（WM Shell 不反向依赖 SystemUI）。
 */
object ExtFreeformBridge {
    interface Host {
        fun openPackageInFreeform(packageName: String)
        fun openPendingIntentInFreeform(pendingIntent: PendingIntent)
        fun openTaskInFreeform(taskId: Int)
        fun enterMiniFromGesture(taskId: Int, startRect: RectF?)
        fun notifyPosted(packageName: String, title: String?, text: String?)
        fun isEnabled(): Boolean

        /** 任务现在是小窗、迷你小窗或贴边。只在 Shell 主线程调用。 */
        fun isSmallWindowTask(taskId: Int): Boolean
    }

    @Volatile
    private var host: Host? = null

    fun attach(host: Host) {
        this.host = host
    }

    fun isEnabled(): Boolean = host?.isEnabled() == true

    /** 小窗已经浮在屏幕上，最近任务里不再重复显示它的卡片。 */
    @JvmStatic
    fun isSmallWindowTask(taskId: Int): Boolean = host?.isSmallWindowTask(taskId) == true

    fun openPackageInFreeform(packageName: String) {
        host?.openPackageInFreeform(packageName)
    }

    fun openPendingIntentInFreeform(pendingIntent: PendingIntent) {
        host?.openPendingIntentInFreeform(pendingIntent)
    }

    fun openTaskInFreeform(taskId: Int) {
        host?.openTaskInFreeform(taskId)
    }

    fun enterMiniFromGesture(taskId: Int, startRect: RectF?) {
        host?.enterMiniFromGesture(taskId, startRect)
    }

    fun notifyPosted(packageName: String, title: String?, text: String?) {
        host?.notifyPosted(packageName, title, text)
    }
}
