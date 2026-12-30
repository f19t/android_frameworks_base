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

import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.android.systemui.res.R
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/**
 * 让状态栏给岛让出位置。
 *
 * 状态栏中间本来就有一个给摄像头开孔留位的空白，两边的时钟和图标会绕开它。这里只把这块空白撑到
 * 和胶囊一样宽，不改状态栏自己的布局逻辑。只在主线程使用。
 */
object IslandStatusBarSpace {
    /** 灵动岛是否打开。 */
    val replacesChips = MutableStateFlow(false)

    /**
     * 灵动岛打开后，主屏幕不再显示系统自带的胶囊，避免同一个活动出现两次。
     *
     * 系统有胶囊时会收起左侧的通知图标，所以要从“能不能显示胶囊”改起，只不画出来是不够的。
     */
    fun canShowChips(displayId: Int, original: Flow<Boolean>): Flow<Boolean> =
        if (displayId != Display.DEFAULT_DISPLAY) original
        else combine(original, replacesChips) { canShow, replaced -> canShow && !replaced }

    private var pillWidth = 0
    private var secondaryWidth = 0
    private var space = WeakReference<View>(null)
    /** 系统按开孔算出的宽度，没有开孔时为 0。 */
    private var cutoutWidth = 0

    /** 状态栏每次按开孔重新计算空白后调用。 */
    @JvmStatic
    fun onCutoutSpaceUpdated(view: View) {
        if (view.context.displayId != Display.DEFAULT_DISPLAY) return
        space = WeakReference(view)
        cutoutWidth = if (view.visibility == View.VISIBLE) view.layoutParams.width else 0
        apply(view)
    }

    /** 岛的大小变化时调用，没有岛时都传 0。 */
    fun update(pillWidth: Int, secondaryWidth: Int) {
        if (this.pillWidth == pillWidth && this.secondaryWidth == secondaryWidth) return
        this.pillWidth = pillWidth
        this.secondaryWidth = secondaryWidth
        com.android.systemui.ext.statusbar.DuoStatusBarStore.setDualIslandActive(secondaryWidth > 0)
        space.get()?.let { apply(it) }
    }

    /** 岛展开时同步淡出状态栏内容，避免时钟和图标透在展开卡片后方。 */
    fun setExpandedProgress(progress: Float) {
        val bar = statusBarView() ?: return
        val alpha = (1f - progress * 2.5f).coerceIn(0f, 1f)
        bar.findViewById<View>(R.id.status_bar_contents)?.transitionAlpha = alpha
        bar.findViewById<View>(R.id.centered_area)?.transitionAlpha = alpha
    }

    /** 主屏幕的状态栏，用来接收从胶囊上开始的下拉手势。 */
    fun statusBarView(): View? = space.get()?.let { view ->
        generateSequence(view.parent) { it.parent }
            .filterIsInstance<View>()
            .firstOrNull { it.id == R.id.status_bar }
    }

    private fun apply(view: View) {
        val width = maxOf(cutoutWidth, pillWidth)
        val params = view.layoutParams as? LinearLayout.LayoutParams ?: return
        val visibility = if (width > 0) View.VISIBLE else View.GONE
        if (params.width != width || view.visibility != visibility) {
            params.width = width
            view.layoutParams = params
            view.visibility = visibility
        }
        // 次要活动的圆点固定在胶囊右侧，只有右半边需要多让一点
        val parent = view.parent as? ViewGroup ?: return
        val rtl = parent.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val start = parent.findViewById<View>(R.id.status_bar_start_side_container) ?: return
        val end = parent.findViewById<View>(R.id.status_bar_end_side_container) ?: return
        val (right, left) = if (rtl) start to end else end to start
        right.setLeftPadding(secondaryWidth)
        left.setLeftPadding(0)
    }

    private fun View.setLeftPadding(padding: Int) {
        if (paddingLeft != padding) setPadding(padding, paddingTop, paddingRight, paddingBottom)
    }
}
