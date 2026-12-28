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

package com.android.systemui.ext.ui

import android.view.HapticFeedbackConstants
import android.view.View

/**
 * 自研界面统一的触感反馈分级，对应主仓库 docs/视觉规范.md 的“触感”。
 *
 * 直接复用 Android 17 的 HapticFeedbackConstants，避免侵入震动服务或绕过系统触感开关。
 */
object ExtHaptics {
    /** 开关或磁贴状态切换。 */
    @JvmStatic
    fun toggle(view: View?, active: Boolean) {
        view?.performHapticFeedback(
            if (active) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
        )
    }

    /** 普通按钮或卡片点击。 */
    @JvmStatic
    fun click(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    /** 响铃三段等分段选择切换。 */
    @JvmStatic
    fun segment(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
    }

    /** 分档滑块跨越整数档位时的轻刻度反馈。 */
    @JvmStatic
    fun sliderStep(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK)
    }

    /** 滑块触顶或触底限位（由调用方锁存防连震）。 */
    @JvmStatic
    fun sliderEdge(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
    }

    /** 跨越手势阈值确认激活（如分离横滑切页、灵动岛展开）。 */
    @JvmStatic
    fun thresholdConfirm(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE)
    }

    /** 跨越手势阈值取消/收起（如反向滑回、灵动岛收起、弹窗下拉关闭）。 */
    @JvmStatic
    fun thresholdCancel(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE)
    }

    /** 长按触发二级详情或菜单。 */
    @JvmStatic
    fun longPress(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
}
