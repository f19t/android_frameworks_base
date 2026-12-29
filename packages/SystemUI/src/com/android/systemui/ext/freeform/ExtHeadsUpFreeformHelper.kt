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

package com.android.systemui.ext.freeform

import android.app.PendingIntent
import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.View
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.wm.shell.ext.freeform.ExtFreeformBridge

/**
 * 通知横幅下拉开小窗助手：
 * 当 `ext_freeform` 开启且用户对顶部横幅通知向下拖拽超过阈值松手时，直接以小窗打开对应通知意图。
 */
object ExtHeadsUpFreeformHelper {
    private const val TRIGGER_DOWN_DP = 72f

    @JvmStatic
    fun shouldLaunchFreeform(
        context: Context,
        entry: NotificationEntry?,
        dragDeltaY: Float,
    ): Boolean {
        if (entry == null || !ExtFreeformBridge.isEnabled()) return false
        val threshold = TRIGGER_DOWN_DP * context.resources.displayMetrics.density
        if (dragDeltaY < threshold) return false
        return resolveContentIntent(entry) != null
    }

    @JvmStatic
    fun tryLaunchFreeform(anchorView: View?, entry: NotificationEntry?): Boolean {
        if (entry == null || !ExtFreeformBridge.isEnabled()) return false
        val intent = resolveContentIntent(entry) ?: return false
        anchorView?.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE)
        ExtFreeformBridge.openPendingIntentInFreeform(intent)
        return true
    }

    private fun resolveContentIntent(entry: NotificationEntry): PendingIntent? =
        entry.sbn?.notification?.contentIntent
}
