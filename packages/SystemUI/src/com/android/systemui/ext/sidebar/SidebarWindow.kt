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

package com.android.systemui.ext.sidebar

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.math.abs

/**
 * 侧边栏感应条（4×96dp，距边 3dp，局部豁免系统返回手势）与展开态模糊弹窗窗口管理。
 */
internal class SidebarWindow(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onOpenApp: (String) -> Unit,
    private val onToolIslandCapture: () -> Unit,
    private val onToolScreenshot: () -> Unit,
    private val onToolRecord: () -> Unit,
    private val onToolLock: () -> Unit,
    private val onTransfer: () -> Unit,
    private val onEdit: () -> Unit,
) {
    private var handleView: View? = null
    private var panelContainer: FrameLayout? = null
    private var panelLifecycle: SimpleLifecycleOwner? = null
    private var currentSettings = SidebarSettings()
    private var isShown = false
    private var isExpanded = false

    private val density: Float
        get() = context.resources.displayMetrics.density

    private fun dp(v: Float): Int = (v * density).toInt()

    fun updateSettings(settings: SidebarSettings) {
        currentSettings = settings
        if (isShown) {
            hideHandle()
            showHandle()
        }
        if (isExpanded) {
            hidePanel()
        }
    }

    fun setVisible(visible: Boolean) {
        if (visible) {
            if (!isShown) showHandle()
        } else {
            hidePanel()
            hideHandle()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showHandle() {
        if (handleView != null) return
        val isDark =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val touchW = dp(18f)
        val barH = dp(96f)
        val barW = dp(4f)
        val edgeMargin = dp(3f)
        val screenH = context.resources.displayMetrics.heightPixels
        val centerY = (screenH * currentSettings.verticalFraction).toInt()

        val root =
            object : FrameLayout(context) {
                override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                    super.onLayout(changed, left, top, right, bottom)
                    // 仅豁免 96dp 感应条高度，不破坏其余区域的系统侧滑返回
                    systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
                }
            }
        val pill =
            View(context).apply {
                background =
                    GradientDrawable().apply {
                        setColor(if (isDark) 0x80FFFFFF.toInt() else 0x6115171B)
                        cornerRadius = barW / 2f
                    }
            }
        val gravity = if (currentSettings.isRight) Gravity.END else Gravity.START
        val lpPill = FrameLayout.LayoutParams(barW, barH, gravity or Gravity.CENTER_VERTICAL)
        if (currentSettings.isRight) {
            lpPill.marginEnd = edgeMargin
        } else {
            lpPill.marginStart = edgeMargin
        }
        root.addView(pill, lpPill)

        var downX = 0f
        var triggered = false
        root.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    triggered = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val inward = if (currentSettings.isRight) -dx else dx
                    if (!triggered && inward > dp(24f)) {
                        triggered = true
                        v.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE)
                        showPanel()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!triggered && abs(event.rawX - downX) < dp(12f)) {
                        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        showPanel()
                    }
                    true
                }
                else -> false
            }
        }

        val lp =
            WindowManager.LayoutParams(
                touchW,
                barH,
                WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                this.gravity = gravity or Gravity.TOP
                y = (centerY - barH / 2).coerceAtLeast(dp(80f))
                title = "ExtSidebarHandle"
            }
        try {
            windowManager.addView(root, lp)
            handleView = root
            isShown = true
        } catch (_: Exception) {
            // 忽略窗口添加失败（如早期启动窗口 token 未就绪）
        }
    }

    private fun hideHandle() {
        val v = handleView ?: return
        handleView = null
        isShown = false
        try {
            windowManager.removeViewImmediate(v)
        } catch (_: Exception) {
        }
    }

    var transferEnabled = false
        set(value) {
            if (field != value && isExpanded) hidePanel()
            field = value
        }

    private fun showPanel() {
        if (isExpanded) return
        val blurEnabled = windowManager.isCrossWindowBlurEnabled
        val owner = SimpleLifecycleOwner()
        owner.moveToResumed()
        panelLifecycle = owner

        val container =
            object : FrameLayout(context) {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK &&
                        event.action == KeyEvent.ACTION_UP
                    ) {
                        hidePanel()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
            }.apply {
                setOnClickListener { hidePanel() }
            }

        val composeView =
            ComposeView(context).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setContent {
                    SidebarPanel(
                        apps = currentSettings.apps,
                        blurEnabled = blurEnabled,
                        onOpenApp = { pkg ->
                            hidePanel()
                            onOpenApp(pkg)
                        },
                        onToolIslandCapture = {
                            hidePanel()
                            onToolIslandCapture()
                        },
                        onToolScreenshot = {
                            hidePanel()
                            onToolScreenshot()
                        },
                        onToolRecord = {
                            hidePanel()
                            onToolRecord()
                        },
                        onToolLock = {
                            hidePanel()
                            onToolLock()
                        },
                        onTransfer = if (transferEnabled) {
                            {
                                hidePanel()
                                onTransfer()
                            }
                        } else null,
                        onEdit = {
                            hidePanel()
                            onEdit()
                        },
                    )
                }
            }

        val gravity = if (currentSettings.isRight) Gravity.END else Gravity.START
        val composeLp =
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                gravity or Gravity.CENTER_VERTICAL,
            ).apply {
                if (currentSettings.isRight) {
                    marginEnd = dp(10f)
                } else {
                    marginStart = dp(10f)
                }
            }
        container.addView(composeView, composeLp)

        val lp =
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_BLUR_BEHIND or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                if (blurEnabled) {
                    blurBehindRadius = dp(20f)
                }
                title = "ExtSidebarPanel"
            }

        try {
            windowManager.addView(container, lp)
            panelContainer = container
            isExpanded = true
        } catch (_: Exception) {
            owner.moveToDestroyed()
            panelLifecycle = null
        }
    }

    fun hidePanel() {
        val v = panelContainer ?: return
        panelContainer = null
        isExpanded = false
        panelLifecycle?.moveToDestroyed()
        panelLifecycle = null
        try {
            windowManager.removeViewImmediate(v)
        } catch (_: Exception) {
        }
    }

    private class SimpleLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val savedState = SavedStateRegistryController.create(this)

        init {
            savedState.performAttach()
            savedState.performRestore(null)
            registry.currentState = Lifecycle.State.CREATED
        }

        override val lifecycle: Lifecycle
            get() = registry

        override val savedStateRegistry: SavedStateRegistry
            get() = savedState.savedStateRegistry

        fun moveToResumed() {
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun moveToDestroyed() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
