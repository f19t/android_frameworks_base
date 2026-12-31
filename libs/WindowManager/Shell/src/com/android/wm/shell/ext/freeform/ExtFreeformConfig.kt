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

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 自研小窗的开关监听与视觉/动效规范常量（严格对齐 docs/视觉规范.md 与 docs/小窗与墓碑设计.md）。
 *
 * 注意：WM Shell 不能依赖 SystemUI 包，此处完全自包含。
 */
object ExtFreeformConfig {
    const val KEY_MASTER = "ext_features_enabled"
    const val KEY_FREEFORM = "ext_freeform"

    // 数量上限（已拍板）
    const val MAX_NORMAL_WINDOWS = 1
    const val MAX_MINI_WINDOWS = 2

    // 竖屏/横屏等比缩放尺寸（dp）
    const val DEFAULT_PORTRAIT_WIDTH_DP = 260f
    const val DEFAULT_LANDSCAPE_MAX_WIDTH_DP = 320f
    const val DEFAULT_LANDSCAPE_WIDTH_RATIO = 0.84f
    const val LANDSCAPE_ASPECT_THRESHOLD = 1.15f
    const val MIN_SCALE_FACTOR = 0.75f
    const val MAX_SCALE_FACTOR = 1.30f

    // 位置与边距（dp）
    const val DEFAULT_MARGIN_RIGHT_DP = 16f
    const val DEFAULT_MARGIN_TOP_DP = 96f
    const val MIN_EDGE_MARGIN_DP = 8f
    const val STATUS_BAR_SAFE_TOP_DP = 36f

    // 小窗装饰层尺寸（dp）
    const val TOP_HANDLE_AREA_HEIGHT_DP = 24f
    const val TOP_PILL_WIDTH_DP = 44f
    const val TOP_PILL_HEIGHT_DP = 4f
    const val BOTTOM_HANDLE_AREA_HEIGHT_DP = 24f
    const val BOTTOM_PILL_WIDTH_DP = 72f
    const val BOTTOM_PILL_HEIGHT_DP = 4f
    const val CORNER_TOUCH_SIZE_DP = 40f
    const val WINDOW_CORNER_RADIUS_DP = 24f
    const val MINI_CORNER_RADIUS_DP = 20f
    const val STROKE_WIDTH_DP = 1f
    const val SHADOW_RADIUS_DP = 22f

    // 操作条（dp）
    const val ACTION_BAR_TOP_OFFSET_DP = 30f
    const val ACTION_BAR_SIDE_MARGIN_DP = 10f

    // 迷你小窗（dp）
    const val MINI_WIDTH_DP = 120f
    const val MINI_EDGE_MARGIN_DP = 12f
    const val MINI_TOP_MARGIN_DP = 56f
    const val MINI_VERTICAL_GAP_DP = 11f
    const val MINI_HOT_ZONE_Y_DP = 120f
    const val MINI_HOT_ZONE_X_DP = 90f

    // 贴边（dp）
    const val EDGE_TAB_WIDTH_DP = 40f
    const val EDGE_TAB_HEIGHT_DP = 56f
    const val EDGE_TAB_ICON_DP = 28f
    const val EDGE_TAB_ICON_RADIUS_DP = 9f
    const val EDGE_TAB_GAP_DP = 8f
    /** 标签离屏幕上下两端至少这么远，避开状态栏和手势条。 */
    const val EDGE_TAB_SAFE_MARGIN_DP = 120f
    const val EDGE_HOT_ZONE_DP = 24f
    const val EDGE_BUBBLE_MAX_WIDTH_DP = 230f
    const val EDGE_BUBBLE_GAP_DP = 8f
    const val EDGE_BUBBLE_DURATION_MS = 4000L

    // IME 避让（dp）
    const val IME_SAFE_TOP_DP = 54f
    const val IME_GAP_ABOVE_KEYBOARD_DP = 12f

    // 弹簧参数与手势阈值（docs/视觉规范.md）
    const val SPRING_OPEN_STIFFNESS = 204f
    const val SPRING_OPEN_DAMPING = 0.80f
    const val SPRING_CLOSE_STIFFNESS = 305f
    const val SPRING_CLOSE_DAMPING = 0.90f
    const val SPRING_FADE_STIFFNESS = 632f
    const val SPRING_FADE_DAMPING = 1.00f
    const val FLING_THRESHOLD_DP_PER_SEC = 300f
    const val DISMISS_DRAG_DP = 72f
    const val FULLSCREEN_DRAG_DP = 72f

    // 颜色（对齐 docs/视觉规范.md）
    const val COLOR_SHEET_LIGHT = 0xFFFFFFFF.toInt()
    const val COLOR_SHEET_DARK = 0xFF24272C.toInt()
    const val COLOR_TEXT_LIGHT = 0xFF15171B.toInt()
    const val COLOR_TEXT_DARK = 0xFFF1F2F5.toInt()
    const val COLOR_DANGER_LIGHT = 0xFFD02B22.toInt()
    const val COLOR_DANGER_DARK = 0xFFFF5E57.toInt()
    const val COLOR_OUTLINE_LIGHT = 0x1415171B
    const val COLOR_OUTLINE_DARK = 0x29FFFFFF
    /** 半透明卡片的深色值。贴边标签不分浅深色都用它，免得被看成卡片的名称。 */
    const val COLOR_EDGE_TAB = 0xCC2C3038.toInt()
    /** 按压底色，取“半透明卡片里的按钮”。 */
    const val COLOR_PRESSED_LIGHT = 0x1415171B
    const val COLOR_PRESSED_DARK = 0x1AFFFFFF
    const val COLOR_HANDLE_LIGHT = 0x6115171B
    const val COLOR_HANDLE_DARK = 0x80FFFFFF.toInt()

    // 墓碑联动状态（与 ITombstoneManager.setFreeformTaskState 保持一致）
    const val TOMBSTONE_STATE_NONE = 0
    const val TOMBSTONE_STATE_VISIBLE = 1
    const val TOMBSTONE_STATE_EDGE_DOCKED = 2

    @Volatile
    private var initialized = false

    @Volatile
    private var enabled = false

    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

    /** 构造早期调用，确保 FreeformComponents.requiresFreeformComponents 读到最新开关值。 */
    @JvmStatic
    fun refreshNow(context: Context) {
        refresh(context.contentResolver)
    }

    @JvmStatic
    fun init(context: Context, handler: Handler) {
        if (initialized) return
        initialized = true
        val resolver = context.contentResolver
        refresh(resolver)
        val observer =
            object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    val prev = enabled
                    refresh(resolver)
                    if (prev != enabled) {
                        listeners.forEach { it(enabled) }
                    }
                }
            }
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(KEY_MASTER),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(KEY_FREEFORM),
            false,
            observer,
            UserHandle.USER_ALL,
        )
    }

    @JvmStatic
    fun isEnabled(): Boolean = enabled

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    private fun refresh(resolver: ContentResolver) {
        val master =
            Settings.Secure.getIntForUser(resolver, KEY_MASTER, 1, UserHandle.USER_SYSTEM) != 0
        val freeform =
            Settings.Secure.getIntForUser(resolver, KEY_FREEFORM, 0, UserHandle.USER_SYSTEM) == 1
        enabled = master && freeform
    }

    fun dp(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    fun dpPx(context: Context, value: Float): Int = dp(context, value).toInt()
}
