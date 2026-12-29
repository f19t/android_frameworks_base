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
import android.app.WindowConfiguration.WINDOWING_MODE_FREEFORM
import android.view.Display
import android.view.SurfaceControl
import com.android.wm.shell.freeform.FreeformTaskTransitionStarter
import com.android.wm.shell.splitscreen.SplitScreenController
import com.android.wm.shell.windowdecor.WindowDecorViewModel

/**
 * 包装原生 [WindowDecorViewModel]：
 * 仅在内屏（DEFAULT_DISPLAY）+ 自由窗口 + `ext_freeform` 开启时交由 [ExtFreeformController] 接管；
 * 外接显示器及开关关闭时 100% 透传给原生 [delegate]。
 */
class ExtFreeformWindowDecorViewModel(
    private val delegate: WindowDecorViewModel,
    private val controller: ExtFreeformController,
) : WindowDecorViewModel {

    private fun shouldHandle(taskInfo: RunningTaskInfo): Boolean =
        ExtFreeformConfig.isEnabled() &&
            taskInfo.displayId == Display.DEFAULT_DISPLAY &&
            taskInfo.windowingMode == WINDOWING_MODE_FREEFORM

    override fun setFreeformTaskTransitionStarter(
        transitionStarter: FreeformTaskTransitionStarter,
    ) {
        delegate.setFreeformTaskTransitionStarter(transitionStarter)
    }

    override fun setSplitScreenController(splitScreenController: SplitScreenController) {
        delegate.setSplitScreenController(splitScreenController)
        controller.setSplitScreenController(splitScreenController)
    }

    override fun onTaskOpening(
        taskInfo: RunningTaskInfo,
        taskSurface: SurfaceControl,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
    ): Boolean {
        if (shouldHandle(taskInfo)) {
            controller.onTaskOpening(taskInfo, taskSurface, startT, finishT)
            return true
        }
        return delegate.onTaskOpening(taskInfo, taskSurface, startT, finishT)
    }

    override fun onTaskInfoChanged(taskInfo: RunningTaskInfo) {
        if (controller.hasTask(taskInfo.taskId)) {
            if (shouldHandle(taskInfo)) {
                controller.onTaskInfoChanged(taskInfo)
            } else {
                controller.onTaskVanished(taskInfo.taskId)
                delegate.onTaskInfoChanged(taskInfo)
            }
            return
        }
        delegate.onTaskInfoChanged(taskInfo)
    }

    override fun onTaskVanished(taskInfo: RunningTaskInfo) {
        if (controller.hasTask(taskInfo.taskId)) {
            controller.onTaskVanished(taskInfo.taskId)
            return
        }
        delegate.onTaskVanished(taskInfo)
    }

    override fun onTaskChanging(
        taskInfo: RunningTaskInfo,
        taskSurface: SurfaceControl,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
    ) {
        if (shouldHandle(taskInfo)) {
            controller.onTaskOpening(taskInfo, taskSurface, startT, finishT)
            return
        }
        if (controller.hasTask(taskInfo.taskId)) {
            controller.onTaskVanished(taskInfo.taskId)
        }
        delegate.onTaskChanging(taskInfo, taskSurface, startT, finishT)
    }

    override fun onTaskClosing(
        taskInfo: RunningTaskInfo,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
    ) {
        if (controller.hasTask(taskInfo.taskId)) {
            controller.onTaskVanished(taskInfo.taskId)
            return
        }
        delegate.onTaskClosing(taskInfo, startT, finishT)
    }

    override fun destroyWindowDecoration(taskInfo: RunningTaskInfo) {
        if (controller.hasTask(taskInfo.taskId)) {
            controller.onTaskVanished(taskInfo.taskId)
            return
        }
        delegate.destroyWindowDecoration(taskInfo)
    }
}
