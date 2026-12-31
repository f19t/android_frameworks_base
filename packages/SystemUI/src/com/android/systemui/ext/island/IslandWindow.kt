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

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.IntRect
import com.android.internal.policy.SystemBarUtils
import com.android.systemui.compose.ComposeInitializer
import com.android.systemui.ext.island.ui.Island
import com.android.systemui.ext.island.ui.IslandDimens
import com.android.systemui.ext.island.ui.IslandUiState
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 岛自己的窗口。
 *
 * 平时只有状态栏那么高，除了胶囊以外的地方不接收触摸；展开前放大到全屏，收起动画结束后再缩回去。
 * 没有活动时移除窗口，不占用资源。只在主线程使用。
 */
class IslandWindow(
    context: Context,
    private val state: IslandUiState,
) {
    private val windowContext: Context =
        context
            .createDisplayContext(
                context
                    .getSystemService(DisplayManager::class.java)!!
                    .getDisplay(Display.DEFAULT_DISPLAY)
            )
            .createWindowContext(LayoutParams.TYPE_STATUS_BAR_SUB_PANEL, null)
    private val windowManager = windowContext.getSystemService(WindowManager::class.java)!!
    private var root: IslandRootView? = null
    private val onBack = OnBackInvokedCallback { setExpanded(false) }
    /** 收起的动画还没有结束，窗口要保持放大。 */
    private var collapsing = false
    private val pillBounds = Rect()
    private val secondaryBounds = Rect()

    /** 有活动且允许显示时保证窗口存在；其余情况等退场动画结束后由 [onSettled] 移除。 */
    fun showIfNeeded() {
        if (root != null || !state.visible || state.items.isEmpty()) return
        val view = IslandRootView(windowContext)
        updateGeometry(view)
        root = view
        windowManager.addView(view, createLayoutParams())
    }

    /** 不等动画，立即移除。 */
    fun remove() {
        IslandStatusBarSpace.setExpandedProgress(0f)
        val view = root ?: return
        root = null
        collapsing = false
        state.expanded = false
        pillBounds.setEmpty()
        secondaryBounds.setEmpty()
        windowManager.removeViewImmediate(view)
    }

    fun setExpanded(expanded: Boolean) {
        val view = root ?: return
        if (state.expanded == expanded) return
        state.expanded = expanded
        collapsing = !expanded
        // 收起时先不缩小，等动画结束
        if (expanded) {
            updateWindow(view, fullScreen = true, focusable = true)
        } else {
            updateWindow(view, fullScreen = true, focusable = false)
            cleanUpLater()
        }
        view.setBackCallback(expanded)
        view.requestLayout()
    }

    /**
     * 动画结束后再检查一次窗口。
     *
     * 状态在一帧之内来回变化时，界面看不到变化，也就不会通知动画结束，窗口会停在放大的状态。
     */
    fun cleanUpLater() {
        val view = root ?: return
        view.postDelayed(
            {
                if (root !== view) return@postDelayed
                collapsing = false
                removeIfHidden()
                if (root === view && !state.expanded) resize(view, fullScreen = false)
            },
            CLEAN_UP_DELAY_MS,
        )
    }

    private fun onSettled(onScreen: Boolean, expanded: Boolean) {
        val view = root ?: return
        if (!onScreen && (!state.visible || state.items.isEmpty())) {
            // 正在合成中，等这一帧结束再移除
            view.post { removeIfHidden() }
        } else if (!expanded && !state.expanded) {
            collapsing = false
            resize(view, fullScreen = false)
        }
    }

    private fun removeIfHidden() {
        if (state.visible && state.items.isNotEmpty()) return
        // 手指还在拉通知面板时移除窗口，会让系统取消这次手势
        if (root?.forwarding == true) return
        remove()
    }

    private fun onPillBounds(pill: IntRect, secondary: IntRect?) {
        pillBounds.set(pill.left, pill.top, pill.right, pill.bottom)
        if (secondary != null) {
            secondaryBounds.set(secondary.left, secondary.top, secondary.right, secondary.bottom)
        } else {
            secondaryBounds.setEmpty()
        }
        val gap = (EDGE_GAP_DP * windowContext.resources.displayMetrics.density).roundToInt()
        IslandStatusBarSpace.update(
            pillBounds.width() + gap * 2,
            // 圆点离右侧的状态图标再远一点，否则看着像同一组图标
            if (secondary != null) secondaryBounds.right - pillBounds.right + gap else 0,
        )
        // 触摸区域在下一次布局时重新计算
        root?.requestLayout()
    }

    private fun updateGeometry(view: IslandRootView) {
        val resources = windowContext.resources
        val density = resources.displayMetrics.density
        val bounds = windowManager.currentWindowMetrics.bounds
        val statusBarHeight = SystemBarUtils.getStatusBarHeight(windowContext)
        val cutout = view.rootWindowInsets?.displayCutout ?: windowContext.display?.cutout
        val hole = cutout?.boundingRectTop?.takeIf { !it.isEmpty && isCentered(it, bounds) }
        val pillHeight = (IslandDimens.PillHeight.value * density).roundToInt()

        val minTopPx = (MIN_TOP_MARGIN_DP * density).roundToInt()
        state.anchorCenterX = hole?.centerX() ?: (bounds.width() / 2)
        // 开孔的范围通常从屏幕顶端算起，中心偏高，这里按状态栏的中线对齐
        state.anchorCenterY = maxOf(statusBarHeight / 2, pillHeight / 2 + minTopPx)
        state.cutoutWidth = hole?.width() ?: 0
        state.collapsedWindowHeight =
            maxOf(statusBarHeight, state.anchorCenterY + pillHeight / 2 + minTopPx)
    }

    /** 只有靠近中间的开孔才能包进胶囊，角上的开孔当作没有。 */
    private fun isCentered(hole: Rect, screen: Rect): Boolean =
        abs(hole.centerX() - screen.width() / 2) < screen.width() / 10

    private fun resize(view: IslandRootView, fullScreen: Boolean) =
        updateWindow(view, fullScreen, focusable = false)

    /** 展开时要能收到返回键，所以临时获得焦点；输入法保持原样。 */
    private fun updateWindow(view: IslandRootView, fullScreen: Boolean, focusable: Boolean) {
        val params = view.layoutParams as? LayoutParams ?: return
        val height = if (fullScreen) LayoutParams.MATCH_PARENT else state.collapsedWindowHeight
        val flags =
            if (focusable) {
                (params.flags and LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or
                    LayoutParams.FLAG_ALT_FOCUSABLE_IM
            } else {
                (params.flags or LayoutParams.FLAG_NOT_FOCUSABLE) and
                    LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()
            }
        if (params.height == height && params.flags == flags) return
        params.height = height
        params.flags = flags
        windowManager.updateViewLayout(view, params)
    }

    private fun createLayoutParams() =
        LayoutParams(
                LayoutParams.MATCH_PARENT,
                state.collapsedWindowHeight,
                LayoutParams.TYPE_STATUS_BAR_SUB_PANEL,
                LayoutParams.FLAG_NOT_FOCUSABLE or
                    LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
                gravity = Gravity.TOP or Gravity.LEFT
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
                title = "ExtIsland"
                // 不参与窗口动画，位置和大小都由自己控制
                windowAnimations = 0
                setTrustedOverlay()
            }

    @SuppressLint("ViewConstructor")
    private inner class IslandRootView(context: Context) : FrameLayout(context) {
        private val insetsListener =
            ViewTreeObserver.OnComputeInternalInsetsListener { info ->
                if (state.expanded) return@OnComputeInternalInsetsListener
                info.setTouchableInsets(
                    ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION
                )
                info.touchableRegion.set(pillBounds)
                if (!secondaryBounds.isEmpty) {
                    info.touchableRegion.op(secondaryBounds, Region.Op.UNION)
                }
            }

        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downEvent: MotionEvent? = null

        private var backRegistered = false

        /** 正在把手势转给状态栏。 */
        var forwarding = false
            private set

        init {
            addView(
                ComposeView(context).apply {
                    setContent {
                        Island(
                            state = state,
                            onExpandedChange = ::setExpanded,
                            onSettled = ::onSettled,
                            onPillBounds = ::onPillBounds,
                        )
                    }
                }
            )
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            state.windowHeight = h
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            ComposeInitializer.onAttachedToWindow(this)
            viewTreeObserver.addOnComputeInternalInsetsListener(insetsListener)
        }

        fun setBackCallback(register: Boolean) {
            if (backRegistered == register) return
            val dispatcher = findOnBackInvokedDispatcher() ?: return
            if (register) {
                dispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    onBack,
                )
            } else {
                dispatcher.unregisterOnBackInvokedCallback(onBack)
            }
            backRegistered = register
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            // 外接键盘和部分导航方式仍然发按键，不走上面的回调
            if (state.expanded &&
                (event.keyCode == KeyEvent.KEYCODE_BACK ||
                    event.keyCode == KeyEvent.KEYCODE_ESCAPE)
            ) {
                if (event.action == KeyEvent.ACTION_UP) setExpanded(false)
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnComputeInternalInsetsListener(insetsListener)
            super.onDetachedFromWindow()
            ComposeInitializer.onDetachedFromWindow(this)
        }

        // 胶囊盖住了状态栏的一部分，从它上面往下拉，仍然要能拉下通知面板。转给状态栏处理，
        // 与直接从状态栏下拉走同一条路。展开后窗口盖住整个屏幕，从状态栏的位置往下拉也一样。
        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    clearDownEvent()
                    if (!state.expanded || event.y <= state.collapsedWindowHeight) {
                        downEvent = MotionEvent.obtain(event)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val down = downEvent ?: return false
                    val dy = event.y - down.y
                    if (dy > touchSlop && dy > abs(event.x - down.x)) {
                        forwarding = true
                        forwardToStatusBar(down)
                        clearDownEvent()
                        return true
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> clearDownEvent()
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!forwarding) return false
            forwardToStatusBar(event)
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                forwarding = false
                post { if (root === this) removeIfHidden() }
            }
            return true
        }

        private fun forwardToStatusBar(event: MotionEvent) {
            // 两个窗口都从屏幕左上角开始，坐标可以直接用
            val copy = MotionEvent.obtain(event)
            IslandStatusBarSpace.statusBarView()?.dispatchTouchEvent(copy)
            copy.recycle()
        }

        private fun clearDownEvent() {
            downEvent?.recycle()
            downEvent = null
        }

        override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
            // 旋转屏幕或改变显示大小时重新对准开孔
            updateGeometry(this)
            // 焦点变化也会走到这里，收起动画放完之前不能缩小
            if (!state.expanded && !collapsing) resize(this, fullScreen = false)
            return super.onApplyWindowInsets(insets)
        }
    }

    private companion object {
        /** 胶囊与两侧时钟、图标之间的距离。 */
        const val EDGE_GAP_DP = 4f
        /** 胶囊与屏幕顶部的最小安全边距，避免无开孔屏幕贴边。 */
        const val MIN_TOP_MARGIN_DP = 4f
        /** 比收起和退场的动画长。 */
        const val CLEAN_UP_DELAY_MS = 1_000L
    }
}
