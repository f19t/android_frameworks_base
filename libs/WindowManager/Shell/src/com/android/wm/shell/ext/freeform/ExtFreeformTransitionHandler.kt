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
import android.os.IBinder
import android.view.Display
import android.view.SurfaceControl
import android.view.WindowManager
import android.window.TransitionInfo
import android.window.TransitionRequestInfo
import android.window.WindowContainerTransaction
import com.android.wm.shell.transition.Transitions

/**
 * 拦截内屏自研小窗 Task 的内部切换与状态变化转场，避免 WMS 将 leash 矩阵重置为 1.0。
 */
class ExtFreeformTransitionHandler(
    private val controller: ExtFreeformController,
) : Transitions.TransitionHandler {

    override fun handleRequest(
        transition: IBinder,
        request: TransitionRequestInfo,
    ): WindowContainerTransaction? {
        if (!ExtFreeformConfig.isEnabled()) return null
        if (request.type != WindowManager.TRANSIT_OPEN &&
            request.type != WindowManager.TRANSIT_TO_FRONT
        ) {
            return null
        }
        // 点桌面图标或通知会带着远程动画，应用自己打开页面时没有，据此只响应用户主动打开
        if (request.remoteTransition == null) return null
        val taskId = request.triggerTask?.taskId ?: return null
        if (!controller.restoreIfDocked(taskId)) return null
        // 由这里接管，桌面的打开动画会把小窗画面放大到全屏
        return WindowContainerTransaction()
    }

    override fun startAnimation(
        transition: IBinder,
        info: TransitionInfo,
        startTransaction: SurfaceControl.Transaction,
        finishTransaction: SurfaceControl.Transaction,
        finishCallback: Transitions.TransitionFinishCallback,
    ): Boolean {
        if (!ExtFreeformConfig.isEnabled()) return false
        var handled = false
        for (change in info.changes) {
            val taskInfo: RunningTaskInfo = change.taskInfo ?: continue
            if (taskInfo.displayId != Display.DEFAULT_DISPLAY) continue
            val state = controller.getTaskState(taskInfo.taskId) ?: continue
            if (state.mode != ExtFreeformMode.FREEFORM &&
                state.mode != ExtFreeformMode.MINI
            ) {
                continue
            }
            if (change.mode == WindowManager.TRANSIT_CLOSE ||
                change.mode == WindowManager.TRANSIT_TO_BACK
            ) {
                continue
            }
            val leash = change.leash
            controller.applyGeometry(startTransaction, state, leash)
            controller.applyGeometry(finishTransaction, state, leash)
            handled = true
        }
        if (!handled) return false
        startTransaction.apply()
        finishCallback.onTransitionFinished(null)
        return true
    }

    /** 辅助：将当前几何属性写入目标 Rect 供上层判断。 */
    fun getTaskVisualBounds(state: ExtFreeformTaskState): Rect =
        Rect(
            state.x.toInt(),
            state.y.toInt(),
            (state.x + state.visualWidth).toInt(),
            (state.y + state.visualHeight).toInt(),
        )
}
