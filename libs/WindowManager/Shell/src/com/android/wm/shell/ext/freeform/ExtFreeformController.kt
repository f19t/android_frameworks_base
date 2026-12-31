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

import android.app.ActivityManager
import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityOptions
import android.app.PendingIntent
import android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD
import android.app.WindowConfiguration.WINDOWING_MODE_FREEFORM
import android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import android.util.SparseArray
import android.view.Display
import android.view.SurfaceControl
import android.window.WindowContainerTransaction
import com.android.wm.shell.ShellTaskOrganizer
import com.android.wm.shell.common.DisplayController
import com.android.wm.shell.common.DisplayImeController
import com.android.wm.shell.common.DisplayImeController.ImePositionProcessor.IME_ANIMATION_DEFAULT
import com.android.wm.shell.common.ShellExecutor
import com.android.wm.shell.shared.split.SplitScreenConstants.SNAP_TO_2_50_50
import com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_POSITION_BOTTOM_OR_RIGHT
import com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_POSITION_TOP_OR_LEFT
import com.android.wm.shell.splitscreen.SplitScreenController
import com.android.wm.shell.sysui.ConfigurationChangeListener
import com.android.wm.shell.sysui.OverviewVisibilityChangeListener
import com.android.wm.shell.sysui.ShellController
import com.android.wm.shell.sysui.ShellInit
import com.android.wm.shell.transition.Transitions
import java.util.Optional
import kotlin.math.abs

/**
 * 自研小窗核心控制器（内屏 DEFAULT_DISPLAY 专用，外接屏桌面模式零干预）。
 *
 * 已落实 6 项拍板规则：
 * 1. 同时最多 1 个普通小窗；再开时已有普通小窗收为迷你小窗（迷你满 2 个则转贴边）；
 * 2. 横屏应用按横屏逻辑尺寸自适应等比缩放；
 * 3. 操作条「分屏」优先直接配对底层普通全屏应用，底层是桌面则进入选第二应用流程；
 * 4. 小窗/迷你态豁免墓碑冻结，贴边后 180 秒交回墓碑原档位；
 * 5. 侧边栏联动与跨进程入口经 [ExtFreeformBridge] 暴露；
 * 6. 开关关闭时彻底让位原生逻辑。
 */
class ExtFreeformController(
    private val context: Context,
    shellInit: ShellInit,
    private val shellController: ShellController,
    private val shellTaskOrganizer: ShellTaskOrganizer,
    private val displayController: DisplayController,
    private val displayImeController: DisplayImeController,
    private val transitions: Transitions,
    private var splitScreenController: Optional<SplitScreenController>,
    private val mainExecutor: ShellExecutor,
    private val mainHandler: Handler,
) :
    DisplayImeController.ImePositionProcessor,
    ExtFreeformDecoration.Callbacks,
    ExtMiniAndEdgeOverlay.Callbacks,
    ExtFreeformBridge.Host {

    private val tasks = SparseArray<ExtFreeformTaskState>()
    private val decorations = SparseArray<ExtFreeformDecoration>()
    private val overlays = SparseArray<ExtMiniAndEdgeOverlay>()
    private val springs = SparseArray<ExtFreeformSpring>()
    /** 动画停下后要做的事。换了目标或取消动画时作废。 */
    private val settleActions = SparseArray<() -> Unit>()
    private val transitionHandler = ExtFreeformTransitionHandler(this)

    private var pendingMiniStartRect: RectF? = null
    private var pendingMiniTaskId: Int = -1
    /** 已经发起、还没有出现的小窗，先从最近任务里去掉。 */
    private var openingTaskId: Int = -1

    init {
        ExtFreeformConfig.refreshNow(context)
        shellInit.addInitCallback(::onInit, this)
    }

    private fun onInit() {
        ExtFreeformConfig.init(context, mainHandler)
        ExtFreeformConfig.addListener { enabled ->
            mainExecutor.execute {
                if (!enabled) releaseAll()
            }
        }
        transitions.addHandler(transitionHandler)
        displayImeController.addPositionProcessor(this)
        listenToShell()
        ExtFreeformBridge.attach(this)
    }

    @Suppress("DEPRECATION")
    private fun listenToShell() {
        shellController.addConfigurationChangeListener(
            object : ConfigurationChangeListener {
                override fun onThemeChanged() {
                    for (i in 0 until decorations.size()) decorations.valueAt(i).onThemeChanged()
                }
            },
        )
        // 最近任务里全是卡片，贴边标签压在上面会被看成卡片的名称
        shellController.addOverviewVisibilityChangeListener(
            object : OverviewVisibilityChangeListener {
                override fun onOverviewShown(displayId: Int) = setEdgeTabsHidden(displayId, true)

                override fun onOverviewHidden(displayId: Int) = setEdgeTabsHidden(displayId, false)
            },
        )
    }

    private fun setEdgeTabsHidden(displayId: Int, hidden: Boolean) {
        if (displayId != Display.DEFAULT_DISPLAY) return
        for (i in 0 until overlays.size()) overlays.valueAt(i).setEdgeHidden(hidden)
    }

    fun setSplitScreenController(controller: SplitScreenController) {
        splitScreenController = Optional.of(controller)
    }

    fun hasTask(taskId: Int): Boolean = tasks.contains(taskId)

    fun getTaskState(taskId: Int): ExtFreeformTaskState? = tasks[taskId]

    /**
     * 贴边或迷你时，用户又从桌面图标或通知打开了这个应用：恢复成小窗。
     * 贴边的画面是隐藏的，不处理的话点了没有任何反应。
     *
     * @return 任务确实处于贴边或迷你
     */
    fun restoreIfDocked(taskId: Int): Boolean {
        val mode = tasks[taskId]?.mode ?: return false
        if (mode != ExtFreeformMode.EDGE && mode != ExtFreeformMode.MINI) return false
        // 正在处理系统的打开请求，等它发起后再改窗口
        mainExecutor.execute { tasks[taskId]?.let { restoreToNormal(it) } }
        return true
    }

    // ==================== 层级 ====================

    /**
     * 小窗始终在普通应用和桌面之上。不设置的话，按主屏键或打开其他应用时内容会沉到底下，
     * 只剩边框悬在屏幕上。
     *
     * @param interactive 普通小窗可以获得焦点；迷你和贴边时把焦点让给下面的应用。
     */
    private fun pinOnTop(state: ExtFreeformTaskState, interactive: Boolean) {
        val wct = WindowContainerTransaction()
        wct.setAlwaysOnTop(state.taskInfo.token, true)
        wct.setFocusable(state.taskInfo.token, interactive)
        if (interactive) wct.reorder(state.taskInfo.token, true)
        shellTaskOrganizer.applyTransaction(wct)
    }

    /** 离开小窗前还原层级和焦点，避免以普通窗口打开时仍然置顶或收不到按键。 */
    private fun unpin(state: ExtFreeformTaskState, wct: WindowContainerTransaction) {
        wct.setAlwaysOnTop(state.taskInfo.token, false)
        wct.setFocusable(state.taskInfo.token, true)
    }

    // ==================== 生命周期 ====================

    private fun cloneLeash(sc: SurfaceControl): SurfaceControl =
        SurfaceControl().apply { copyFrom(sc, "ExtFreeform") }

    fun onTaskOpening(
        taskInfo: RunningTaskInfo,
        leash: SurfaceControl,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
    ) {
        if (taskInfo.taskId == openingTaskId) openingTaskId = -1
        val existing = tasks[taskInfo.taskId]
        if (existing != null) {
            existing.taskInfo = taskInfo
            existing.isTaskVisible = true
            if (!existing.leash.isValid || (leash.isValid && !leash.isSameSurface(existing.leash))) {
                if (existing.leash.isValid) existing.leash.release()
                existing.leash = if (leash.isValid) cloneLeash(leash) else SurfaceControl()
            }
            syncOrientationAndBounds(existing)
            if (existing.leash.isValid) {
                applyGeometry(startT, existing, existing.leash)
                applyGeometry(finishT, existing, existing.leash)
            }
            return
        }

        // 规则 1：单活跃普通小窗，再开时将已有普通小窗自动收为迷你或贴边
        val isPendingMini = taskInfo.taskId == pendingMiniTaskId
        if (!isPendingMini) {
            demoteExistingNormalWindow(excludingTaskId = taskInfo.taskId)
        }

        val ownedLeash = if (leash.isValid) cloneLeash(leash) else SurfaceControl()
        val state = ExtFreeformTaskState(taskInfo = taskInfo, leash = ownedLeash)
        computeInitialGeometry(state)
        if (isPendingMini) {
            val startRect = pendingMiniStartRect
            pendingMiniTaskId = -1
            pendingMiniStartRect = null
            if (startRect != null) {
                state.x = startRect.left
                state.y = startRect.top
                state.scale = (startRect.width() / state.logicalBounds.width().coerceAtLeast(1))
                    .coerceIn(0.25f, 1.0f)
            }
            tasks.put(state.taskId, state)
            ensureUiHelpers(state)
            if (state.leash.isValid) {
                applyGeometry(startT, state, state.leash)
                applyGeometry(finishT, state, state.leash)
            }
            transitionToMini(state)
        } else {
            tasks.put(state.taskId, state)
            ensureUiHelpers(state)
            pinOnTop(state, interactive = true)
            reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_VISIBLE)
            if (state.leash.isValid) {
                applyGeometry(startT, state, state.leash)
                applyGeometry(finishT, state, state.leash)
            }
        }
    }

    fun onTaskInfoChanged(taskInfo: RunningTaskInfo) {
        val state = tasks[taskInfo.taskId] ?: return
        state.taskInfo = taskInfo
        state.isTaskVisible = taskInfo.isVisible
        val t = SurfaceControl.Transaction()
        syncOrientationAndBounds(state)
        applyGeometry(t, state, state.leash)
        t.apply()
    }

    fun onTaskVanished(taskId: Int) {
        val state = tasks[taskId] ?: return
        tasks.remove(taskId)
        cancelSpring(taskId)
        springs.remove(taskId)
        decorations[taskId]?.release()
        decorations.remove(taskId)
        overlays[taskId]?.release()
        overlays.remove(taskId)
        if (state.leash.isValid) state.leash.release()
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_NONE)
        compactMiniSlots()
    }

    private fun releaseAll() {
        val ids = ArrayList<Int>(tasks.size())
        for (i in 0 until tasks.size()) {
            ids.add(tasks.keyAt(i))
        }
        ids.forEach { id ->
            tasks[id]?.let {
                // 贴边的应用画面是隐藏的，直接退到后台；其余的恢复全屏
                if (it.mode == ExtFreeformMode.EDGE) sendToBackground(it) else requestFullscreen(it)
            }
            onTaskVanished(id)
        }
    }

    private fun ensureUiHelpers(state: ExtFreeformTaskState) {
        if (decorations[state.taskId] == null) {
            decorations.put(state.taskId, ExtFreeformDecoration(context, state, this))
        }
        if (overlays[state.taskId] == null) {
            val overlay = ExtMiniAndEdgeOverlay(context, state, this)
            overlay.setEdgeHidden(shellController.isOverviewVisible(Display.DEFAULT_DISPLAY))
            overlays.put(state.taskId, overlay)
        }
    }

    // ==================== 规则 1：单活跃普通小窗挤占流转 ====================

    private fun demoteExistingNormalWindow(excludingTaskId: Int) {
        // 收起时可能会把更早的应用退到后台，先取出来再处理
        (0 until tasks.size())
            .map { tasks.valueAt(it) }
            .filter { it.taskId != excludingTaskId && it.mode == ExtFreeformMode.FREEFORM }
            .forEach { transitionToMini(it) }
    }

    private fun activeMiniTasks(excludingTaskId: Int): List<ExtFreeformTaskState> {
        val list = ArrayList<ExtFreeformTaskState>()
        for (i in 0 until tasks.size()) {
            val s = tasks.valueAt(i)
            if (s.taskId != excludingTaskId && s.mode == ExtFreeformMode.MINI) {
                list.add(s)
            }
        }
        return list.sortedBy { it.enteredMiniAtMs }
    }

    private fun compactMiniSlots() {
        val (screenW, _) = displaySize()
        for (side in ExtEdgeSide.entries) {
            val minis = activeMiniTasks(-1).filter { it.miniSide == side }.sortedBy { it.miniSlot }
            minis.forEachIndexed { idx, s ->
                if (s.miniSlot != idx) {
                    s.miniSlot = idx
                    val target = computeMiniTarget(s, screenW, idx)
                    animateStateTo(s, target.first, target.second, target.third, isOpen = false)
                }
            }
        }
    }

    /** 同一侧已经有一个迷你小窗时排在它下面。 */
    private fun freeMiniSlot(state: ExtFreeformTaskState, side: ExtEdgeSide): Int {
        val sameSide = activeMiniTasks(state.taskId).filter { it.miniSide == side }
        return if (sameSide.any { it.miniSlot == 0 }) 1 else 0
    }

    // ==================== 规则 2：横屏自适应等比缩放 ====================

    private fun displaySize(): Pair<Int, Int> {
        val layout = displayController.getDisplayLayout(Display.DEFAULT_DISPLAY)
        return if (layout != null) {
            layout.width() to layout.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun displayStableBounds(): Rect {
        val layout = displayController.getDisplayLayout(Display.DEFAULT_DISPLAY)
        val stable = Rect()
        if (layout != null) {
            layout.getStableBounds(stable)
            if (!stable.isEmpty) return stable
        }
        val (rawW, rawH) = displaySize()
        stable.set(0, 0, rawW, rawH)
        return stable
    }

    private fun computeLogicalBounds(landscape: Boolean): Rect {
        val (rawW, rawH) = displaySize()
        val stable = displayStableBounds()
        val portraitW = minOf(rawW, rawH)
        val portraitH = maxOf(rawW, rawH)
        val stableTop = stable.top.coerceAtLeast(0)
        val logicalW: Int
        val logicalH: Int
        if (landscape) {
            logicalW = portraitH
            logicalH = portraitW.coerceAtMost((rawH - stableTop).coerceAtLeast(1))
        } else {
            logicalW = portraitW
            val maxPortraitLogicalH = (portraitH - stableTop).coerceAtLeast(1)
            logicalH =
                if (rawH >= rawW) {
                    stable.height().coerceIn(1, maxPortraitLogicalH)
                } else {
                    maxPortraitLogicalH
                }
        }
        return Rect(0, stableTop, logicalW, stableTop + logicalH)
    }

    private fun avoidActiveMiniWindows(
        excludingTaskId: Int,
        proposedX: Float,
        proposedY: Float,
        normalW: Float,
        normalH: Float,
    ): Pair<Float, Float> {
        val minis = activeMiniTasks(excludingTaskId)
        if (minis.isEmpty()) return proposedX to proposedY
        val (screenW, screenH) = displaySize()
        val edge = ExtFreeformConfig.dp(context, ExtFreeformConfig.MIN_EDGE_MARGIN_DP)
        val gap = ExtFreeformConfig.dp(context, 12f)
        val topSafe = ExtFreeformConfig.dp(context, ExtFreeformConfig.STATUS_BAR_SAFE_TOP_DP) +
            ExtFreeformConfig.dp(context, ExtFreeformConfig.TOP_HANDLE_AREA_HEIGHT_DP)

        val miniRects = minis.map { mini ->
            val (tx, ty, ms) = computeMiniTarget(mini, screenW, mini.miniSlot)
            val mw = mini.logicalBounds.width() * ms
            val mh = mini.logicalBounds.height() * ms
            RectF(tx, ty, tx + mw, ty + mh)
        }
        if (miniRects.none { it.left > screenW / 2f }) {
            return proposedX to proposedY
        }

        val x = edge
        var shiftedY = proposedY
        for (rect in miniRects.sortedBy { it.top }) {
            val overlapsH = x < rect.right && x + normalW > rect.left
            val overlapsV = shiftedY < rect.bottom && shiftedY + normalH > rect.top
            if (overlapsH && overlapsV) {
                shiftedY = rect.bottom + gap
            }
        }
        val maxY = (screenH - normalH * 0.3f).coerceAtLeast(topSafe)
        val y = shiftedY.coerceIn(topSafe, maxY)
        return x to y
    }

    private fun isLandscapeTask(taskInfo: RunningTaskInfo): Boolean {
        val orient = taskInfo.configuration.orientation
        if (orient == Configuration.ORIENTATION_LANDSCAPE) return true
        val bounds = taskInfo.configuration.windowConfiguration.bounds
        if (bounds.height() > 0 &&
            bounds.width().toFloat() / bounds.height() > ExtFreeformConfig.LANDSCAPE_ASPECT_THRESHOLD
        ) {
            return true
        }
        return false
    }

    private fun computeInitialGeometry(state: ExtFreeformTaskState) {
        val (rawW, _) = displaySize()
        val landscape = isLandscapeTask(state.taskInfo)
        state.isLandscape = landscape

        val bounds = computeLogicalBounds(landscape)
        val targetWidthPx =
            if (landscape) {
                minOf(
                    rawW * ExtFreeformConfig.DEFAULT_LANDSCAPE_WIDTH_RATIO,
                    ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_LANDSCAPE_MAX_WIDTH_DP),
                )
            } else {
                ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_PORTRAIT_WIDTH_DP)
            }
        state.logicalBounds.set(bounds)
        state.baseScale = (targetWidthPx / bounds.width().coerceAtLeast(1)).coerceIn(0.35f, 0.95f)
        state.scale = state.baseScale

        val rightMargin = ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_MARGIN_RIGHT_DP)
        val topMargin = ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_MARGIN_TOP_DP)
        val initialX = (rawW - state.visualWidth - rightMargin).coerceAtLeast(0f)
        val (finalX, finalY) = avoidActiveMiniWindows(
            state.taskId,
            initialX,
            topMargin,
            state.visualWidth,
            state.visualHeight,
        )
        state.x = finalX
        state.y = finalY
        state.rememberNormalGeometry()

        // 锁定全屏逻辑尺寸（top = stableTop，避免高度超屏裁剪），App 不触发窄屏重排
        val wct = WindowContainerTransaction()
        wct.setBounds(state.taskInfo.token, Rect(state.logicalBounds))
        shellTaskOrganizer.applyTransaction(wct)
    }

    private fun syncOrientationAndBounds(state: ExtFreeformTaskState) {
        if (state.imeSavedLogicalHeight != null) return
        val landscape = isLandscapeTask(state.taskInfo)
        if (landscape == state.isLandscape) return
        val (rawW, _) = displaySize()
        state.isLandscape = landscape
        val bounds = computeLogicalBounds(landscape)
        state.logicalBounds.set(bounds)
        val targetWidthPx =
            if (landscape) {
                minOf(
                    rawW * ExtFreeformConfig.DEFAULT_LANDSCAPE_WIDTH_RATIO,
                    ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_LANDSCAPE_MAX_WIDTH_DP),
                )
            } else {
                ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_PORTRAIT_WIDTH_DP)
            }
        state.baseScale = (targetWidthPx / bounds.width().coerceAtLeast(1)).coerceIn(0.35f, 0.95f)
        if (state.mode == ExtFreeformMode.FREEFORM) {
            state.scale = state.baseScale
            clampNormalPosition(state)
            val wct = WindowContainerTransaction()
            wct.setBounds(state.taskInfo.token, Rect(state.logicalBounds))
            shellTaskOrganizer.applyTransaction(wct)
        } else if (state.mode == ExtFreeformMode.MINI) {
            val target = computeMiniTarget(state, rawW, state.miniSlot)
            state.x = target.first
            state.y = target.second
            state.scale = target.third
        }
    }

    fun applyGeometry(
        t: SurfaceControl.Transaction,
        state: ExtFreeformTaskState,
        leash: SurfaceControl,
    ) {
        if (!leash.isValid) return
        val (screenW, _) = displaySize()
        if (!state.exitAnimating &&
            (state.mode == ExtFreeformMode.EDGE || state.mode == ExtFreeformMode.CLOSED)
        ) {
            t.hide(leash)
        } else {
            val k = state.drawScale.coerceIn(0.15f, 1.5f)
            val radiusPx =
                if (state.mode != ExtFreeformMode.FREEFORM) {
                    ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_CORNER_RADIUS_DP) / k
                } else {
                    0f
                }
            val shadowPx = ExtFreeformConfig.dp(context, ExtFreeformConfig.SHADOW_RADIUS_DP) / k
            t.setMatrix(leash, k, 0f, 0f, k)
            t.setPosition(leash, state.drawX.toFloat(), state.drawY.toFloat())
            t.setWindowCrop(leash, state.logicalBounds.width(), state.logicalBounds.height())
            t.setCornerRadius(leash, radiusPx)
            t.setShadowRadius(leash, shadowPx)
            if (state.isTaskVisible) t.show(leash)
        }
        decorations[state.taskId]?.attachOrUpdate(t)
        overlays[state.taskId]?.update(t, screenW)
    }

    private fun clampNormalPosition(state: ExtFreeformTaskState) {
        val (x, y) = clampedPosition(state.x, state.y, state.visualWidth, state.visualHeight)
        state.x = x
        state.y = y
    }

    private fun clampedPosition(x: Float, y: Float, width: Float, height: Float): Pair<Float, Float> {
        val (screenW, screenH) = displaySize()
        val edge = ExtFreeformConfig.dp(context, ExtFreeformConfig.MIN_EDGE_MARGIN_DP)
        val topSafe = ExtFreeformConfig.dp(context, ExtFreeformConfig.STATUS_BAR_SAFE_TOP_DP) +
            ExtFreeformConfig.dp(context, ExtFreeformConfig.TOP_HANDLE_AREA_HEIGHT_DP)
        return x.coerceIn(edge, (screenW - width - edge).coerceAtLeast(edge)) to
            y.coerceIn(topSafe, (screenH - height * 0.3f).coerceAtLeast(topSafe))
    }

    // ==================== 四态切换 ====================

    private fun transitionToMini(state: ExtFreeformTaskState, preferredSide: ExtEdgeSide? = null) {
        if (state.mode == ExtFreeformMode.FREEFORM) {
            state.rememberNormalGeometry()
        }
        clearImeAdjustment(state)
        val existing = activeMiniTasks(state.taskId)
        if (existing.size >= ExtFreeformConfig.MAX_MINI_WINDOWS) {
            val oldest = existing.first()
            transitionToEdge(oldest, oldest.miniSide)
        }
        val (screenW, _) = displaySize()
        if (preferredSide != null) state.miniSide = preferredSide
        val slot = freeMiniSlot(state, state.miniSide)
        state.mode = ExtFreeformMode.MINI
        state.exitAnimating = false
        state.miniSlot = slot
        state.enteredMiniAtMs = SystemClock.uptimeMillis()
        pinOnTop(state, interactive = false)
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_VISIBLE)

        val target = computeMiniTarget(state, screenW, slot)
        animateStateTo(state, target.first, target.second, target.third, isOpen = false)
    }

    private fun miniScale(state: ExtFreeformTaskState): Float {
        val miniW = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_WIDTH_DP)
        return (miniW / state.logicalBounds.width().coerceAtLeast(1)).coerceIn(0.18f, 0.5f)
    }

    private fun computeMiniTarget(
        state: ExtFreeformTaskState,
        screenW: Int,
        slot: Int,
    ): Triple<Float, Float, Float> {
        val miniW = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_WIDTH_DP)
        val miniScale = miniScale(state)
        val miniH = state.logicalBounds.height() * miniScale
        val edge = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_EDGE_MARGIN_DP)
        val top = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_TOP_MARGIN_DP)
        val gap = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_VERTICAL_GAP_DP)
        val targetX =
            if (state.miniSide == ExtEdgeSide.LEFT) edge
            else (screenW - miniW - edge).coerceAtLeast(edge)
        val targetY = top + slot * (miniH + gap)
        return Triple(targetX, targetY, miniScale)
    }

    /**
     * 贴到屏幕边：画面缩小着滑出屏幕，原处留下应用图标。
     *
     * @param anchorY 希望标签的中心停在哪里，松手时用手指的位置。
     */
    private fun transitionToEdge(
        state: ExtFreeformTaskState,
        side: ExtEdgeSide,
        anchorY: Float = state.y + state.visualHeight / 2f,
    ) {
        if (state.mode == ExtFreeformMode.FREEFORM) {
            state.rememberNormalGeometry()
        }
        clearImeAdjustment(state)
        val tabH = ExtFreeformConfig.dp(context, ExtFreeformConfig.EDGE_TAB_HEIGHT_DP)
        val (dockSide, tabY) = findEdgeSlot(state, side, anchorY - tabH / 2f)
        state.mode = ExtFreeformMode.EDGE
        state.edgeSide = dockSide
        state.edgeY = tabY
        state.dockedAtMs = SystemClock.uptimeMillis()
        state.exitAnimating = true
        pinOnTop(state, interactive = false)
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_EDGE_DOCKED)

        val scale = minOf(state.scale, miniScale(state))
        val width = state.logicalBounds.width() * scale
        val height = state.logicalBounds.height() * scale
        val shadow = ExtFreeformConfig.dp(context, ExtFreeformConfig.SHADOW_RADIUS_DP)
        val (screenW, _) = displaySize()
        animateStateTo(
            state,
            targetX = if (dockSide == ExtEdgeSide.LEFT) -width - shadow else screenW + shadow,
            targetY = tabY + (tabH - height) / 2f,
            targetScale = scale,
            isOpen = false,
        ) {
            state.exitAnimating = false
            val t = SurfaceControl.Transaction()
            applyGeometry(t, state, state.leash)
            t.apply()
        }
        compactMiniSlots()
    }

    /**
     * 给贴边标签找位置：同侧已有标签时上下错开，这一侧满了换到另一侧。
     * 两侧都满时，这一侧最早贴边的应用退到后台，不关闭。
     */
    private fun findEdgeSlot(
        state: ExtFreeformTaskState,
        side: ExtEdgeSide,
        wantedY: Float,
    ): Pair<ExtEdgeSide, Float> {
        freeEdgeY(state, side, wantedY)?.let { return side to it }
        val otherSide = if (side == ExtEdgeSide.LEFT) ExtEdgeSide.RIGHT else ExtEdgeSide.LEFT
        freeEdgeY(state, otherSide, wantedY)?.let { return otherSide to it }
        val oldest = dockedTasks(state, side).minByOrNull { it.dockedAtMs } ?: return side to wantedY
        val y = oldest.edgeY
        sendToBackground(oldest)
        return side to y
    }

    private fun dockedTasks(excluding: ExtFreeformTaskState, side: ExtEdgeSide) =
        (0 until tasks.size())
            .map { tasks.valueAt(it) }
            .filter { it !== excluding && it.mode == ExtFreeformMode.EDGE && it.edgeSide == side }

    /** 离 [wantedY] 最近、又不压住同侧其他标签的位置；没有空位时返回 null。 */
    private fun freeEdgeY(state: ExtFreeformTaskState, side: ExtEdgeSide, wantedY: Float): Float? {
        val (_, screenH) = displaySize()
        val tabH = ExtFreeformConfig.dp(context, ExtFreeformConfig.EDGE_TAB_HEIGHT_DP)
        val step = tabH + ExtFreeformConfig.dp(context, ExtFreeformConfig.EDGE_TAB_GAP_DP)
        val min = ExtFreeformConfig.dp(context, ExtFreeformConfig.EDGE_TAB_SAFE_MARGIN_DP)
        val max = (screenH - min - tabH).coerceAtLeast(min)
        val taken = dockedTasks(state, side).map { it.edgeY }
        val wanted = wantedY.coerceIn(min, max)
        return (listOf(wanted) + taken.flatMap { listOf(it - step, it + step) })
            .filter { y -> y in min..max && taken.all { abs(it - y) > step - 1f } }
            .minByOrNull { abs(it - wanted) }
    }

    private fun restoreToNormal(state: ExtFreeformTaskState) {
        demoteExistingNormalWindow(excludingTaskId = state.taskId)
        state.mode = ExtFreeformMode.FREEFORM
        state.exitAnimating = false
        pinOnTop(state, interactive = true)
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_VISIBLE)
        compactMiniSlots()
        val targetScale = state.savedNormalScale.coerceIn(
            state.baseScale * ExtFreeformConfig.MIN_SCALE_FACTOR,
            state.baseScale * ExtFreeformConfig.MAX_SCALE_FACTOR,
        )
        val normalW = state.logicalBounds.width() * targetScale
        val normalH = state.logicalBounds.height() * targetScale
        // 拖到屏幕边收起时记下的位置有一半在屏幕外，恢复前先拉回来
        val (savedX, savedY) =
            clampedPosition(state.savedNormalX, state.savedNormalY, normalW, normalH)
        val (targetX, targetY) = avoidActiveMiniWindows(
            state.taskId,
            savedX,
            savedY,
            normalW,
            normalH,
        )
        animateStateTo(state, targetX, targetY, targetScale, isOpen = true)
    }

    private fun requestFullscreen(state: ExtFreeformTaskState) {
        clearImeAdjustment(state)
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_NONE)
        if (state.leash.isValid) {
            // 迷你小窗的圆角和阴影不带到全屏
            SurfaceControl.Transaction()
                .setCornerRadius(state.leash, 0f)
                .setShadowRadius(state.leash, 0f)
                .apply()
        }
        val wct = WindowContainerTransaction()
        unpin(state, wct)
        wct.setWindowingMode(state.taskInfo.token, WINDOWING_MODE_FULLSCREEN)
        wct.setBounds(state.taskInfo.token, Rect())
        wct.reorder(state.taskInfo.token, true)
        shellTaskOrganizer.applyTransaction(wct)
    }

    /** 向上甩出屏幕。应用只是退到后台，还能从最近任务找回来；真正关闭要点操作条的“关闭”。 */
    private fun flingAway(state: ExtFreeformTaskState, vy: Float) {
        clearImeAdjustment(state)
        state.mode = ExtFreeformMode.CLOSED
        state.exitAnimating = true
        val scale = state.scale * FLING_AWAY_SCALE
        val width = state.logicalBounds.width() * scale
        val height = state.logicalBounds.height() * scale
        val shadow = ExtFreeformConfig.dp(context, ExtFreeformConfig.SHADOW_RADIUS_DP)
        animateStateTo(
            state,
            targetX = state.x + (state.visualWidth - width) / 2f,
            targetY = -height - shadow * 2,
            targetScale = scale,
            isOpen = false,
            velY = vy.coerceAtMost(0f),
        ) {
            sendToBackground(state)
        }
        compactMiniSlots()
    }

    /** 退出小窗并退到后台，保留在最近任务里，再打开时是全屏。 */
    private fun sendToBackground(state: ExtFreeformTaskState) {
        clearImeAdjustment(state)
        state.mode = ExtFreeformMode.CLOSED
        state.exitAnimating = false
        val leash = state.leash
        if (leash.isValid) {
            // 还原缩放和圆角，否则再次打开时会带着小窗的样子。隐藏后由打开时的过渡动画重新显示
            SurfaceControl.Transaction()
                .hide(leash)
                .setMatrix(leash, 1f, 0f, 0f, 1f)
                .setPosition(leash, 0f, 0f)
                .setWindowCrop(leash, null)
                .setCornerRadius(leash, 0f)
                .setShadowRadius(leash, 0f)
                .apply()
        }
        val wct = WindowContainerTransaction()
        unpin(state, wct)
        wct.setWindowingMode(state.taskInfo.token, WINDOWING_MODE_FULLSCREEN)
        wct.setBounds(state.taskInfo.token, Rect())
        wct.reorder(state.taskInfo.token, false)
        shellTaskOrganizer.applyTransaction(wct)
        onTaskVanished(state.taskId)
    }

    private fun requestClose(state: ExtFreeformTaskState) {
        clearImeAdjustment(state)
        state.mode = ExtFreeformMode.CLOSED
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_NONE)
        val wct = WindowContainerTransaction()
        wct.removeTask(state.taskInfo.token)
        shellTaskOrganizer.applyTransaction(wct)
        onTaskVanished(state.taskId)
    }

    // ==================== 规则 3：操作条「分屏」智能配对 ====================

    private fun enterSmartSplit(state: ExtFreeformTaskState) {
        val split = splitScreenController.orElse(null) ?: run {
            requestFullscreen(state)
            return
        }
        val bottomTaskId = findUnderlyingFullscreenAppTaskId(state.taskId)
        clearImeAdjustment(state)
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_NONE)
        val wct = WindowContainerTransaction()
        unpin(state, wct)
        shellTaskOrganizer.applyTransaction(wct)
        if (bottomTaskId != -1) {
            split.startTasks(
                state.taskId,
                null,
                bottomTaskId,
                null,
                SPLIT_POSITION_TOP_OR_LEFT,
                SNAP_TO_2_50_50,
                null,
                null,
            )
        } else {
            split.startTask(
                state.taskId,
                SPLIT_POSITION_TOP_OR_LEFT,
                null,
                null,
                0,
            )
        }
    }

    private fun findUnderlyingFullscreenAppTaskId(excludingTaskId: Int): Int {
        val atm = ActivityManager.getService() ?: return -1
        val running = try {
            atm.getTasks(12)
        } catch (_: Exception) {
            return -1
        }
        for (info in running) {
            if (info.taskId == excludingTaskId) continue
            if (info.displayId != Display.DEFAULT_DISPLAY) continue
            if (!info.isVisible) continue
            if (info.windowingMode == WINDOWING_MODE_FULLSCREEN &&
                info.activityType == ACTIVITY_TYPE_STANDARD
            ) {
                return info.taskId
            }
        }
        return -1
    }

    // ==================== 规则 4：墓碑 3 分钟延迟冻结联动 ====================

    private fun reportTombstoneState(state: ExtFreeformTaskState, tombstoneState: Int) {
        if (state.lastTombstoneState == tombstoneState) return
        val pkg = state.packageName ?: return
        state.lastTombstoneState = tombstoneState
        try {
            ActivityManager.getService()
                .tombstoneManager
                ?.setFreeformTaskState(pkg, state.taskInfo.userId, tombstoneState)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update tombstone freeform state for $pkg", e)
        }
    }

    // ==================== 弹簧动画 ====================

    private fun animateStateTo(
        state: ExtFreeformTaskState,
        targetX: Float,
        targetY: Float,
        targetScale: Float,
        isOpen: Boolean,
        velX: Float = 0f,
        velY: Float = 0f,
        onSettled: (() -> Unit)? = null,
    ) {
        if (onSettled != null) {
            settleActions.put(state.taskId, onSettled)
        } else {
            settleActions.remove(state.taskId)
        }
        var spring = springs[state.taskId]
        if (spring == null) {
            spring = ExtFreeformSpring(
                onUpdate = { x, y, s ->
                    state.x = x
                    state.y = y
                    state.scale = s
                    val t = SurfaceControl.Transaction()
                    applyGeometry(t, state, state.leash)
                    t.apply()
                },
                onEnd = {
                    val action = settleActions[state.taskId]
                    settleActions.remove(state.taskId)
                    action?.invoke()
                },
            )
            springs.put(state.taskId, spring)
        }
        spring.animateTo(
            startX = state.x,
            startY = state.y,
            startScale = state.scale,
            targetX = targetX,
            targetY = targetY,
            targetScale = targetScale,
            stiffness =
                if (isOpen) ExtFreeformConfig.SPRING_OPEN_STIFFNESS
                else ExtFreeformConfig.SPRING_CLOSE_STIFFNESS,
            dampingRatio =
                if (isOpen) ExtFreeformConfig.SPRING_OPEN_DAMPING
                else ExtFreeformConfig.SPRING_CLOSE_DAMPING,
            velX = velX,
            velY = velY,
        )
    }

    private fun cancelSpring(taskId: Int) {
        springs[taskId]?.cancel()
        settleActions.remove(taskId)
    }

    // ==================== IME 避让（先上移至 54dp，再缩逻辑高度） ====================

    override fun onImeStartPositioning(
        displayId: Int,
        hiddenTop: Int,
        shownTop: Int,
        showing: Boolean,
        isFloating: Boolean,
        t: SurfaceControl.Transaction?,
    ): Int {
        if (displayId != Display.DEFAULT_DISPLAY || isFloating || !ExtFreeformConfig.isEnabled()) {
            return IME_ANIMATION_DEFAULT
        }
        val active = findActiveNormalTask() ?: return IME_ANIMATION_DEFAULT
        if (showing) {
            val safeTop = ExtFreeformConfig.dp(context, ExtFreeformConfig.IME_SAFE_TOP_DP)
            val gap = ExtFreeformConfig.dp(context, ExtFreeformConfig.IME_GAP_ABOVE_KEYBOARD_DP)
            val bottomLimit = shownTop - gap
            if (active.imeSavedY == null) {
                active.imeSavedY = active.y
            }
            val currentBottom = active.y + active.visualHeight
            if (currentBottom > bottomLimit) {
                val targetY = (bottomLimit - active.visualHeight).coerceAtLeast(safeTop)
                animateStateTo(active, active.x, targetY, active.scale, isOpen = true)
                val projectedBottom = targetY + active.visualHeight
                if (projectedBottom > bottomLimit) {
                    val allowedVisualH = (bottomLimit - safeTop).coerceAtLeast(
                        ExtFreeformConfig.dp(context, 160f),
                    )
                    val newLogicalH = (allowedVisualH / active.scale).toInt().coerceAtLeast(320)
                    if (active.imeSavedLogicalHeight == null) {
                        active.imeSavedLogicalHeight = active.logicalBounds.height()
                        active.imeSavedLogicalBottom = active.logicalBounds.bottom
                    }
                    active.logicalBounds.bottom = active.logicalBounds.top + newLogicalH
                    val wct = WindowContainerTransaction()
                    wct.setBounds(active.taskInfo.token, Rect(active.logicalBounds))
                    shellTaskOrganizer.applyTransaction(wct)
                }
            }
        } else {
            restoreImeAdjustment(active)
        }
        return IME_ANIMATION_DEFAULT
    }

    private fun restoreImeAdjustment(state: ExtFreeformTaskState) {
        val savedY = state.imeSavedY
        val savedH = state.imeSavedLogicalHeight
        state.imeSavedY = null
        state.imeSavedLogicalHeight = null
        state.imeSavedLogicalBottom = null
        if (savedH != null) {
            state.logicalBounds.bottom = state.logicalBounds.top + savedH
            val wct = WindowContainerTransaction()
            wct.setBounds(state.taskInfo.token, Rect(state.logicalBounds))
            shellTaskOrganizer.applyTransaction(wct)
        }
        if (savedY != null && state.mode == ExtFreeformMode.FREEFORM) {
            animateStateTo(state, state.x, savedY, state.scale, isOpen = false)
        }
    }

    private fun clearImeAdjustment(state: ExtFreeformTaskState) {
        val savedH = state.imeSavedLogicalHeight
        state.imeSavedY = null
        state.imeSavedLogicalHeight = null
        state.imeSavedLogicalBottom = null
        if (savedH != null) {
            state.logicalBounds.bottom = state.logicalBounds.top + savedH
        }
    }

    private fun findActiveNormalTask(): ExtFreeformTaskState? {
        for (i in 0 until tasks.size()) {
            val s = tasks.valueAt(i)
            if (s.mode == ExtFreeformMode.FREEFORM) return s
        }
        return null
    }

    // ==================== 装饰层手势回调 ====================

    private fun onShellMain(
        state: ExtFreeformTaskState,
        block: () -> Unit,
    ) {
        mainExecutor.execute {
            if (tasks[state.taskId] !== state) return@execute
            block()
        }
    }

    /** 触摸事件比状态切换晚到时丢掉，例如双击时的第二下。 */
    private fun onShellMainIn(
        mode: ExtFreeformMode,
        state: ExtFreeformTaskState,
        block: () -> Unit,
    ) = onShellMain(state) { if (state.mode == mode) block() }

    override fun onMoveStart(state: ExtFreeformTaskState) =
        onShellMainIn(ExtFreeformMode.FREEFORM, state) { cancelSpring(state.taskId) }

    override fun onMove(state: ExtFreeformTaskState, x: Float, y: Float) =
        onShellMainIn(ExtFreeformMode.FREEFORM, state) {
            state.x = x
            state.y = y
            val t = SurfaceControl.Transaction()
            applyGeometry(t, state, state.leash)
            t.apply()
        }

    override fun onMoveEnd(
        state: ExtFreeformTaskState,
        rawX: Float,
        rawY: Float,
        vx: Float,
        vy: Float,
    ) = onShellMainIn(ExtFreeformMode.FREEFORM, state) {
        val (screenW, _) = displaySize()
        val miniY = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_HOT_ZONE_Y_DP)
        val miniX = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_HOT_ZONE_X_DP)
        val edgeZone = ExtFreeformConfig.dp(context, ExtFreeformConfig.EDGE_HOT_ZONE_DP)
        when {
            rawY < miniY && (rawX < miniX || rawX > screenW - miniX) -> {
                transitionToMini(state, if (rawX < screenW / 2f) ExtEdgeSide.LEFT else ExtEdgeSide.RIGHT)
            }
            rawX < edgeZone -> transitionToEdge(state, ExtEdgeSide.LEFT, rawY)
            rawX > screenW - edgeZone -> transitionToEdge(state, ExtEdgeSide.RIGHT, rawY)
            else -> {
                clampNormalPosition(state)
                state.rememberNormalGeometry()
                animateStateTo(state, state.x, state.y, state.scale, isOpen = false, vx, vy)
            }
        }
    }

    override fun onScale(state: ExtFreeformTaskState, anchorRight: Boolean, deltaPx: Float) =
        onShellMainIn(ExtFreeformMode.FREEFORM, state) {
            cancelSpring(state.taskId)
            val logicalW = state.logicalBounds.width().coerceAtLeast(1)
            val rightEdge = state.x + state.visualWidth
            val deltaW = if (anchorRight) -deltaPx else deltaPx
            val newScale =
                ((state.visualWidth + deltaW) / logicalW).coerceIn(
                    state.baseScale * ExtFreeformConfig.MIN_SCALE_FACTOR,
                    state.baseScale * ExtFreeformConfig.MAX_SCALE_FACTOR,
                )
            state.scale = newScale
            if (anchorRight) {
                state.x = rightEdge - state.visualWidth
            }
            val t = SurfaceControl.Transaction()
            applyGeometry(t, state, state.leash)
            t.apply()
        }

    override fun onScaleEnd(state: ExtFreeformTaskState) =
        onShellMainIn(ExtFreeformMode.FREEFORM, state) {
            clampNormalPosition(state)
            state.rememberNormalGeometry()
            val t = SurfaceControl.Transaction()
            applyGeometry(t, state, state.leash)
            t.apply()
        }

    override fun onBottomDrag(state: ExtFreeformTaskState, dyPx: Float) =
        onShellMainIn(ExtFreeformMode.FREEFORM, state) {
            cancelSpring(state.taskId)
            // 窗口跟着手指：上推缩小（松手退到后台），下拉放大（松手全屏）
            val progress = (abs(dyPx) / ExtFreeformConfig.dp(context, BOTTOM_DRAG_RANGE_DP)).coerceIn(0f, 1f)
            val factor = if (dyPx < 0f) 1f - 0.25f * progress else 1f + 0.12f * progress
            val savedWidth = state.logicalBounds.width() * state.savedNormalScale
            state.scale = state.savedNormalScale * factor
            state.x = state.savedNormalX + (savedWidth - state.visualWidth) / 2f
            state.y = state.savedNormalY + if (dyPx < 0f) dyPx * 0.5f else 0f
            val t = SurfaceControl.Transaction()
            applyGeometry(t, state, state.leash)
            t.apply()
        }

    override fun onBottomDragEnd(state: ExtFreeformTaskState, dyPx: Float, vyDpPerSec: Float) =
        onShellMainIn(ExtFreeformMode.FREEFORM, state) {
            val threshold = ExtFreeformConfig.dp(context, ExtFreeformConfig.FULLSCREEN_DRAG_DP)
            when {
                dyPx > threshold || vyDpPerSec > ExtFreeformConfig.FLING_THRESHOLD_DP_PER_SEC -> {
                    requestFullscreen(state)
                }
                dyPx < -threshold || vyDpPerSec < -ExtFreeformConfig.FLING_THRESHOLD_DP_PER_SEC -> {
                    flingAway(state, vyDpPerSec * context.resources.displayMetrics.density)
                }
                else ->
                    animateStateTo(
                        state,
                        state.savedNormalX,
                        state.savedNormalY,
                        state.savedNormalScale,
                        isOpen = false,
                    )
            }
        }

    override fun onRequestFullscreen(state: ExtFreeformTaskState) =
        onShellMain(state) { requestFullscreen(state) }

    override fun onRequestSplit(state: ExtFreeformTaskState) =
        onShellMain(state) { enterSmartSplit(state) }

    override fun onRequestMini(state: ExtFreeformTaskState) =
        onShellMain(state) { transitionToMini(state) }

    override fun onRequestClose(state: ExtFreeformTaskState) =
        onShellMain(state) { requestClose(state) }

    // ==================== 迷你 / 贴边手势回调 ====================

    override fun onMiniMove(state: ExtFreeformTaskState, x: Float, y: Float) =
        onShellMainIn(ExtFreeformMode.MINI, state) {
            cancelSpring(state.taskId)
            state.x = x
            state.y = y
            val t = SurfaceControl.Transaction()
            applyGeometry(t, state, state.leash)
            t.apply()
        }

    override fun onMiniMoveEnd(
        state: ExtFreeformTaskState,
        rawX: Float,
        rawY: Float,
        vx: Float,
        vy: Float,
    ) = onShellMainIn(ExtFreeformMode.MINI, state) {
        val (screenW, _) = displaySize()
        val edgeZone = ExtFreeformConfig.dp(context, ExtFreeformConfig.EDGE_HOT_ZONE_DP)
        val fling =
            ExtFreeformConfig.dp(context, ExtFreeformConfig.FLING_THRESHOLD_DP_PER_SEC)
        when {
            rawX < edgeZone -> transitionToEdge(state, ExtEdgeSide.LEFT, rawY)
            rawX > screenW - edgeZone -> transitionToEdge(state, ExtEdgeSide.RIGHT, rawY)
            else -> {
                // 快速滑动按方向，慢速按松手的位置，决定停在哪一侧
                val toLeft =
                    if (abs(vx) > fling) vx < 0f
                    else state.x + state.visualWidth / 2f < screenW / 2f
                val side = if (toLeft) ExtEdgeSide.LEFT else ExtEdgeSide.RIGHT
                if (side != state.miniSide) {
                    state.miniSlot = freeMiniSlot(state, side)
                    state.miniSide = side
                    compactMiniSlots()
                }
                val target = computeMiniTarget(state, screenW, state.miniSlot)
                animateStateTo(state, target.first, target.second, target.third, isOpen = false, vx, vy)
            }
        }
    }

    override fun onMiniSingleTap(state: ExtFreeformTaskState) =
        onShellMainIn(ExtFreeformMode.MINI, state) { restoreToNormal(state) }

    override fun onMiniLongPress(state: ExtFreeformTaskState) =
        onShellMainIn(ExtFreeformMode.MINI, state) { requestFullscreen(state) }

    override fun onMiniDismiss(state: ExtFreeformTaskState, vy: Float) =
        onShellMainIn(ExtFreeformMode.MINI, state) { flingAway(state, vy) }

    override fun onEdgeTap(state: ExtFreeformTaskState) =
        onShellMainIn(ExtFreeformMode.EDGE, state) { restoreToNormal(state) }

    // ==================== ExtFreeformBridge.Host ====================

    override fun isEnabled(): Boolean = ExtFreeformConfig.isEnabled()

    override fun isSmallWindowTask(taskId: Int): Boolean {
        if (taskId == openingTaskId) return true
        val state = tasks[taskId] ?: return false
        return state.mode != ExtFreeformMode.CLOSED
    }

    /** 从最近任务打开小窗后回到桌面，不把满屏卡片留在小窗后面。 */
    private fun goHome() {
        val home =
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivityAsUser(home, UserHandle.CURRENT)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to leave overview", e)
        }
    }

    override fun openPackageInFreeform(packageName: String) {
        if (!ExtFreeformConfig.isEnabled()) return
        mainExecutor.execute { launchPackageInFreeform(packageName) }
    }

    private fun launchPackageInFreeform(packageName: String) {
        // 已经是小窗、迷你或贴边时直接恢复，再启动一次不会有反应
        val existing =
            (0 until tasks.size())
                .map { tasks.valueAt(it) }
                .firstOrNull { it.packageName == packageName && it.mode != ExtFreeformMode.CLOSED }
        if (existing != null) {
            restoreToNormal(existing)
            return
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
        if (shellController.isOverviewVisible(Display.DEFAULT_DISPLAY)) goHome()
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic().apply {
            launchWindowingMode = WINDOWING_MODE_FREEFORM
            launchDisplayId = Display.DEFAULT_DISPLAY
        }
        try {
            context.startActivityAsUser(launchIntent, options.toBundle(), UserHandle.CURRENT)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to launch $packageName in freeform", e)
        }
    }

    override fun openPendingIntentInFreeform(pendingIntent: PendingIntent) {
        if (!ExtFreeformConfig.isEnabled()) return
        val options = ActivityOptions.makeBasic().apply {
            launchWindowingMode = WINDOWING_MODE_FREEFORM
            launchDisplayId = Display.DEFAULT_DISPLAY
        }
        try {
            pendingIntent.send(options.toBundle())
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "PendingIntent canceled for freeform launch", e)
        }
    }

    override fun openTaskInFreeform(taskId: Int) {
        if (!ExtFreeformConfig.isEnabled()) return
        mainExecutor.execute {
            // 先去掉卡片再离开最近任务，桌面刷新列表时才不会又加回来
            if (tasks[taskId] == null) markOpening(taskId)
            // 这个入口只有最近任务在用。先回桌面再打开，桌面才不会盖住小窗
            goHome()
            launchTaskInFreeform(taskId)
        }
    }

    private fun markOpening(taskId: Int) {
        openingTaskId = taskId
        // 没有打开成功时恢复它在最近任务里的卡片
        mainExecutor.executeDelayed(
            { if (openingTaskId == taskId) openingTaskId = -1 },
            OPENING_TIMEOUT_MS,
        )
    }

    private fun launchTaskInFreeform(taskId: Int) {
        val existing = tasks[taskId]
        if (existing != null) {
            restoreToNormal(existing)
            return
        }
        val options = ActivityOptions.makeBasic().apply {
            launchWindowingMode = WINDOWING_MODE_FREEFORM
            launchDisplayId = Display.DEFAULT_DISPLAY
        }
        try {
            ActivityManager.getService().startActivityFromRecents(taskId, options.toBundle())
        } catch (e: Exception) {
            if (openingTaskId == taskId) openingTaskId = -1
            Log.w(TAG, "Failed to open task #$taskId in freeform", e)
        }
    }

    override fun enterMiniFromGesture(taskId: Int, startRect: RectF?) {
        if (!ExtFreeformConfig.isEnabled()) return
        mainExecutor.execute {
            val existing = tasks[taskId]
            if (existing != null) {
                transitionToMini(existing)
                return@execute
            }
            pendingMiniTaskId = taskId
            pendingMiniStartRect = startRect
            markOpening(taskId)
            launchTaskInFreeform(taskId)
        }
    }

    override fun notifyPosted(packageName: String, title: String?, text: String?) {
        if (!ExtFreeformConfig.isEnabled()) return
        mainExecutor.execute {
            val (screenW, _) = displaySize()
            for (i in 0 until tasks.size()) {
                val s = tasks.valueAt(i)
                if (s.mode == ExtFreeformMode.EDGE && s.packageName == packageName) {
                    overlays[s.taskId]?.showMessageBubble(title, text, screenW)
                }
            }
        }
    }

    companion object {
        private const val TAG = "ExtFreeform"
        /** 手指移动这么远时，跟手缩放达到最大。 */
        private const val BOTTOM_DRAG_RANGE_DP = 180f
        /** 向上甩出屏幕时顺带缩小一些。 */
        private const val FLING_AWAY_SCALE = 0.8f
        private const val OPENING_TIMEOUT_MS = 3_000L
    }
}
