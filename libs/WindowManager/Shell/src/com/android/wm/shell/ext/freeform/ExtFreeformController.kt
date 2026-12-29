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
import com.android.wm.shell.sysui.ShellInit
import com.android.wm.shell.transition.Transitions
import java.util.Optional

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
    private val transitionHandler = ExtFreeformTransitionHandler(this)

    private var pendingMiniStartRect: RectF? = null
    private var pendingMiniTaskId: Int = -1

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
        ExtFreeformBridge.attach(this)
    }

    fun setSplitScreenController(controller: SplitScreenController) {
        splitScreenController = Optional.of(controller)
    }

    fun hasTask(taskId: Int): Boolean = tasks.contains(taskId)

    fun getTaskState(taskId: Int): ExtFreeformTaskState? = tasks[taskId]

    // ==================== 生命周期 ====================

    fun onTaskOpening(
        taskInfo: RunningTaskInfo,
        leash: SurfaceControl,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
    ) {
        val existing = tasks[taskInfo.taskId]
        if (existing != null) {
            existing.taskInfo = taskInfo
            existing.leash = leash
            syncOrientationAndBounds(existing, startT)
            applyGeometry(startT, existing, leash)
            applyGeometry(finishT, existing, leash)
            return
        }

        // 规则 1：单活跃普通小窗，再开时将已有普通小窗自动收为迷你或贴边
        val isPendingMini = taskInfo.taskId == pendingMiniTaskId
        if (!isPendingMini) {
            demoteExistingNormalWindow(excludingTaskId = taskInfo.taskId)
        }

        val state = ExtFreeformTaskState(taskInfo = taskInfo, leash = leash)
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
            applyGeometry(startT, state, leash)
            applyGeometry(finishT, state, leash)
            transitionToMini(state)
        } else {
            tasks.put(state.taskId, state)
            ensureUiHelpers(state)
            reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_VISIBLE)
            applyGeometry(startT, state, leash)
            applyGeometry(finishT, state, leash)
        }
    }

    fun onTaskInfoChanged(taskInfo: RunningTaskInfo) {
        val state = tasks[taskInfo.taskId] ?: return
        state.taskInfo = taskInfo
        val t = SurfaceControl.Transaction()
        syncOrientationAndBounds(state, t)
        applyGeometry(t, state, state.leash)
        t.apply()
    }

    fun onTaskVanished(taskId: Int) {
        val state = tasks[taskId] ?: return
        tasks.remove(taskId)
        springs[taskId]?.cancel()
        springs.remove(taskId)
        decorations[taskId]?.release()
        decorations.remove(taskId)
        overlays[taskId]?.release()
        overlays.remove(taskId)
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_NONE)
        compactMiniSlots()
    }

    private fun releaseAll() {
        val ids = ArrayList<Int>(tasks.size())
        for (i in 0 until tasks.size()) {
            ids.add(tasks.keyAt(i))
        }
        ids.forEach { id ->
            tasks[id]?.let { requestFullscreen(it) }
            onTaskVanished(id)
        }
    }

    private fun ensureUiHelpers(state: ExtFreeformTaskState) {
        if (decorations[state.taskId] == null) {
            decorations.put(state.taskId, ExtFreeformDecoration(context, state, this))
        }
        if (overlays[state.taskId] == null) {
            overlays.put(state.taskId, ExtMiniAndEdgeOverlay(context, state, this))
        }
    }

    // ==================== 规则 1：单活跃普通小窗挤占流转 ====================

    private fun demoteExistingNormalWindow(excludingTaskId: Int) {
        for (i in 0 until tasks.size()) {
            val other = tasks.valueAt(i)
            if (other.taskId == excludingTaskId) continue
            if (other.mode == ExtFreeformMode.FREEFORM) {
                transitionToMini(other)
            }
        }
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
        val minis = activeMiniTasks(-1).sortedBy { it.miniSlot }
        val (screenW, _) = displaySize()
        minis.forEachIndexed { idx, s ->
            if (s.miniSlot != idx) {
                s.miniSlot = idx
                val target = computeMiniTarget(s, screenW, idx)
                animateStateTo(s, target.first, target.second, target.third, isOpen = false)
            }
        }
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
        val (rawW, rawH) = displaySize()
        val portraitW = minOf(rawW, rawH)
        val portraitH = maxOf(rawW, rawH)
        val landscape = isLandscapeTask(state.taskInfo)
        state.isLandscape = landscape

        val logicalW: Int
        val logicalH: Int
        val targetWidthPx: Float
        if (landscape) {
            logicalW = portraitH
            logicalH = portraitW
            targetWidthPx =
                minOf(
                    rawW * ExtFreeformConfig.DEFAULT_LANDSCAPE_WIDTH_RATIO,
                    ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_LANDSCAPE_MAX_WIDTH_DP),
                )
        } else {
            logicalW = portraitW
            logicalH = portraitH
            targetWidthPx = ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_PORTRAIT_WIDTH_DP)
        }
        state.logicalBounds.set(0, 0, logicalW, logicalH)
        state.baseScale = (targetWidthPx / logicalW.coerceAtLeast(1)).coerceIn(0.35f, 0.95f)
        state.scale = state.baseScale

        val rightMargin = ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_MARGIN_RIGHT_DP)
        val topMargin = ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_MARGIN_TOP_DP)
        state.x = (rawW - state.visualWidth - rightMargin).coerceAtLeast(0f)
        state.y = topMargin
        state.rememberNormalGeometry()

        // 锁定全屏逻辑尺寸，App 不触发窄屏重排
        val wct = WindowContainerTransaction()
        wct.setBounds(state.taskInfo.token, Rect(0, 0, logicalW, logicalH))
        shellTaskOrganizer.applyTransaction(wct)
    }

    private fun syncOrientationAndBounds(state: ExtFreeformTaskState, t: SurfaceControl.Transaction) {
        if (state.imeSavedLogicalHeight != null) return
        val landscape = isLandscapeTask(state.taskInfo)
        if (landscape == state.isLandscape) return
        val (rawW, rawH) = displaySize()
        val portraitW = minOf(rawW, rawH)
        val portraitH = maxOf(rawW, rawH)
        state.isLandscape = landscape
        val logicalW = if (landscape) portraitH else portraitW
        val logicalH = if (landscape) portraitW else portraitH
        state.logicalBounds.set(0, 0, logicalW, logicalH)
        val targetWidthPx =
            if (landscape) {
                minOf(
                    rawW * ExtFreeformConfig.DEFAULT_LANDSCAPE_WIDTH_RATIO,
                    ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_LANDSCAPE_MAX_WIDTH_DP),
                )
            } else {
                ExtFreeformConfig.dp(context, ExtFreeformConfig.DEFAULT_PORTRAIT_WIDTH_DP)
            }
        state.baseScale = (targetWidthPx / logicalW.coerceAtLeast(1)).coerceIn(0.35f, 0.95f)
        if (state.mode == ExtFreeformMode.FREEFORM) {
            state.scale = state.baseScale
            clampNormalPosition(state)
            val wct = WindowContainerTransaction()
            wct.setBounds(state.taskInfo.token, Rect(0, 0, logicalW, logicalH))
            shellTaskOrganizer.applyTransaction(wct)
        } else if (state.mode == ExtFreeformMode.MINI) {
            val target = computeMiniTarget(state, rawW, state.miniSlot)
            state.x = target.first
            state.y = target.second
            state.scale = target.third
        }
        applyGeometry(t, state, state.leash)
    }

    fun applyGeometry(
        t: SurfaceControl.Transaction,
        state: ExtFreeformTaskState,
        leash: SurfaceControl,
    ) {
        val (screenW, _) = displaySize()
        if (state.mode == ExtFreeformMode.EDGE || state.mode == ExtFreeformMode.CLOSED) {
            t.hide(leash)
        } else {
            val k = state.scale.coerceIn(0.15f, 1.5f)
            val radiusDp =
                if (state.mode == ExtFreeformMode.MINI) {
                    ExtFreeformConfig.MINI_CORNER_RADIUS_DP
                } else {
                    ExtFreeformConfig.WINDOW_CORNER_RADIUS_DP
                }
            val radiusPx = ExtFreeformConfig.dp(context, radiusDp) / k
            val shadowPx = ExtFreeformConfig.dp(context, ExtFreeformConfig.SHADOW_RADIUS_DP) / k
            t.setMatrix(leash, k, 0f, 0f, k)
            t.setPosition(leash, state.x, state.y)
            t.setWindowCrop(leash, state.logicalBounds.width(), state.logicalBounds.height())
            t.setCornerRadius(leash, radiusPx)
            t.setShadowRadius(leash, shadowPx)
            t.show(leash)
        }
        decorations[state.taskId]?.attachOrUpdate(t)
        overlays[state.taskId]?.update(t, screenW)
    }

    private fun clampNormalPosition(state: ExtFreeformTaskState) {
        val (screenW, screenH) = displaySize()
        val edge = ExtFreeformConfig.dp(context, ExtFreeformConfig.MIN_EDGE_MARGIN_DP)
        val topSafe = ExtFreeformConfig.dp(context, ExtFreeformConfig.STATUS_BAR_SAFE_TOP_DP) +
            ExtFreeformConfig.dp(context, ExtFreeformConfig.TOP_HANDLE_AREA_HEIGHT_DP)
        state.x = state.x.coerceIn(edge, (screenW - state.visualWidth - edge).coerceAtLeast(edge))
        state.y = state.y.coerceIn(topSafe, (screenH - state.visualHeight * 0.3f).coerceAtLeast(topSafe))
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
            transitionToEdge(oldest, preferredSide ?: oldest.edgeSide)
        }
        val (screenW, _) = displaySize()
        val slot = if (activeMiniTasks(state.taskId).any { it.miniSlot == 0 }) 1 else 0
        state.mode = ExtFreeformMode.MINI
        state.miniSlot = slot
        state.enteredMiniAtMs = SystemClock.uptimeMillis()
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_VISIBLE)

        val target = computeMiniTarget(state, screenW, slot)
        animateStateTo(state, target.first, target.second, target.third, isOpen = false)
    }

    private fun computeMiniTarget(
        state: ExtFreeformTaskState,
        screenW: Int,
        slot: Int,
    ): Triple<Float, Float, Float> {
        val miniW = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_WIDTH_DP)
        val miniScale = (miniW / state.logicalBounds.width().coerceAtLeast(1)).coerceIn(0.18f, 0.5f)
        val miniH = state.logicalBounds.height() * miniScale
        val edge = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_EDGE_MARGIN_DP)
        val top = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_TOP_MARGIN_DP)
        val gap = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_VERTICAL_GAP_DP)
        val targetX = (screenW - miniW - edge).coerceAtLeast(edge)
        val targetY = top + slot * (miniH + gap)
        return Triple(targetX, targetY, miniScale)
    }

    private fun transitionToEdge(state: ExtFreeformTaskState, side: ExtEdgeSide) {
        if (state.mode == ExtFreeformMode.FREEFORM) {
            state.rememberNormalGeometry()
        }
        clearImeAdjustment(state)
        // 同侧替换：若已有同侧贴边任务，将其收回关闭
        for (i in 0 until tasks.size()) {
            val other = tasks.valueAt(i)
            if (other.taskId != state.taskId &&
                other.mode == ExtFreeformMode.EDGE &&
                other.edgeSide == side
            ) {
                requestClose(other)
                break
            }
        }
        state.mode = ExtFreeformMode.EDGE
        state.edgeSide = side
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_EDGE_DOCKED)
        val t = SurfaceControl.Transaction()
        applyGeometry(t, state, state.leash)
        t.apply()
        compactMiniSlots()
    }

    private fun restoreToNormal(state: ExtFreeformTaskState) {
        demoteExistingNormalWindow(excludingTaskId = state.taskId)
        state.mode = ExtFreeformMode.FREEFORM
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_VISIBLE)
        val targetScale = state.savedNormalScale.coerceIn(
            state.baseScale * ExtFreeformConfig.MIN_SCALE_FACTOR,
            state.baseScale * ExtFreeformConfig.MAX_SCALE_FACTOR,
        )
        animateStateTo(state, state.savedNormalX, state.savedNormalY, targetScale, isOpen = true)
        compactMiniSlots()
    }

    private fun requestFullscreen(state: ExtFreeformTaskState) {
        clearImeAdjustment(state)
        reportTombstoneState(state, ExtFreeformConfig.TOMBSTONE_STATE_NONE)
        val wct = WindowContainerTransaction()
        wct.setWindowingMode(state.taskInfo.token, WINDOWING_MODE_FULLSCREEN)
        wct.setBounds(state.taskInfo.token, Rect())
        wct.reorder(state.taskInfo.token, true)
        shellTaskOrganizer.applyTransaction(wct)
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
    ) {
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

    override fun onMoveStart(state: ExtFreeformTaskState) {
        springs[state.taskId]?.cancel()
    }

    override fun onMove(state: ExtFreeformTaskState, x: Float, y: Float) {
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
    ) {
        val (screenW, _) = displaySize()
        val miniY = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_HOT_ZONE_Y_DP)
        val miniX = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_HOT_ZONE_X_DP)
        val edgeZone = ExtFreeformConfig.dp(context, ExtFreeformConfig.EDGE_HOT_ZONE_DP)
        when {
            rawY < miniY && (rawX < miniX || rawX > screenW - miniX) -> {
                transitionToMini(state, if (rawX < screenW / 2f) ExtEdgeSide.LEFT else ExtEdgeSide.RIGHT)
            }
            rawX < edgeZone -> transitionToEdge(state, ExtEdgeSide.LEFT)
            rawX > screenW - edgeZone -> transitionToEdge(state, ExtEdgeSide.RIGHT)
            else -> {
                clampNormalPosition(state)
                state.rememberNormalGeometry()
                animateStateTo(state, state.x, state.y, state.scale, isOpen = false, vx, vy)
            }
        }
    }

    override fun onScale(state: ExtFreeformTaskState, anchorRight: Boolean, deltaPx: Float) {
        springs[state.taskId]?.cancel()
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

    override fun onScaleEnd(state: ExtFreeformTaskState) {
        clampNormalPosition(state)
        state.rememberNormalGeometry()
        val t = SurfaceControl.Transaction()
        applyGeometry(t, state, state.leash)
        t.apply()
    }

    override fun onBottomDragEnd(state: ExtFreeformTaskState, dyPx: Float, vyDpPerSec: Float) {
        val threshold = ExtFreeformConfig.dp(context, ExtFreeformConfig.FULLSCREEN_DRAG_DP)
        when {
            dyPx > threshold || vyDpPerSec > ExtFreeformConfig.FLING_THRESHOLD_DP_PER_SEC -> {
                requestFullscreen(state)
            }
            dyPx < -threshold || vyDpPerSec < -ExtFreeformConfig.FLING_THRESHOLD_DP_PER_SEC -> {
                requestClose(state)
            }
        }
    }

    override fun onRequestFullscreen(state: ExtFreeformTaskState) = requestFullscreen(state)

    override fun onRequestSplit(state: ExtFreeformTaskState) = enterSmartSplit(state)

    override fun onRequestMini(state: ExtFreeformTaskState) = transitionToMini(state)

    override fun onRequestClose(state: ExtFreeformTaskState) = requestClose(state)

    // ==================== 迷你 / 贴边手势回调 ====================

    override fun onMiniMove(state: ExtFreeformTaskState, x: Float, y: Float) {
        springs[state.taskId]?.cancel()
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
    ) {
        val (screenW, _) = displaySize()
        val edgeZone = ExtFreeformConfig.dp(context, ExtFreeformConfig.EDGE_HOT_ZONE_DP)
        when {
            rawX < edgeZone -> transitionToEdge(state, ExtEdgeSide.LEFT)
            rawX > screenW - edgeZone -> transitionToEdge(state, ExtEdgeSide.RIGHT)
            else -> {
                val target = computeMiniTarget(state, screenW, state.miniSlot)
                animateStateTo(state, target.first, target.second, target.third, isOpen = false, vx, vy)
            }
        }
    }

    override fun onMiniSingleTap(state: ExtFreeformTaskState) = restoreToNormal(state)

    override fun onMiniDoubleTap(state: ExtFreeformTaskState) = requestFullscreen(state)

    override fun onMiniDismiss(state: ExtFreeformTaskState) = requestClose(state)

    override fun onEdgeTap(state: ExtFreeformTaskState) = restoreToNormal(state)

    // ==================== ExtFreeformBridge.Host ====================

    override fun isEnabled(): Boolean = ExtFreeformConfig.isEnabled()

    override fun openPackageInFreeform(packageName: String) {
        if (!ExtFreeformConfig.isEnabled()) return
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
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
        val existing = tasks[taskId]
        if (existing != null) {
            mainExecutor.execute { restoreToNormal(existing) }
            return
        }
        val options = ActivityOptions.makeBasic().apply {
            launchWindowingMode = WINDOWING_MODE_FREEFORM
            launchDisplayId = Display.DEFAULT_DISPLAY
        }
        try {
            ActivityManager.getService().startActivityFromRecents(taskId, options.toBundle())
        } catch (e: Exception) {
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
            openTaskInFreeform(taskId)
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
    }
}
