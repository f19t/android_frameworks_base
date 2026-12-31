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

package com.android.systemui.ext.controlcenter

import android.app.UiModeManager
import android.hardware.display.ColorDisplayManager
import android.hardware.display.NightDisplayListener
import com.android.systemui.dagger.NightDisplayListenerModule
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.settings.UserTracker
import com.android.systemui.statusbar.policy.BatteryController
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** 长按亮度滑块后的“夜间光效”和“深色主题”，与系统的同名磁贴改的是同一个设置。 */
@SysUISingleton
class ControlCenterDisplayModes
@Inject
constructor(
    private val userTracker: UserTracker,
    private val nightDisplayListenerBuilder: NightDisplayListenerModule.Builder,
    private val batteryController: BatteryController,
) {
    val isNightLightAvailable: Boolean
        get() = ColorDisplayManager.isNightDisplayAvailable(userTracker.userContext)

    val isAutoBrightnessAvailable: Boolean
        get() =
            userTracker.userContext.resources.getBoolean(
                com.android.internal.R.bool.config_automatic_brightness_available
            )

    val nightLight: Flow<Boolean> =
        callbackFlow {
                val listener = nightDisplayListenerBuilder.setUser(userTracker.userId).build()
                listener.setCallback(
                    object : NightDisplayListener.Callback {
                        override fun onActivated(activated: Boolean) {
                            trySend(activated)
                        }
                    }
                )
                trySend(colorDisplayManager()?.isNightDisplayActivated() == true)
                awaitClose { listener.setCallback(null) }
            }
            .conflate()

    /** 省电模式会强制使用深色主题，此时不能切换。 */
    val isPowerSave: Flow<Boolean> =
        callbackFlow {
                val callback =
                    object : BatteryController.BatteryStateChangeCallback {
                        override fun onPowerSaveChanged(isPowerSave: Boolean) {
                            trySend(isPowerSave)
                        }
                    }
                batteryController.addCallback(callback)
                trySend(batteryController.isPowerSave())
                awaitClose { batteryController.removeCallback(callback) }
            }
            .conflate()

    fun setNightLight(activated: Boolean) {
        colorDisplayManager()?.setNightDisplayActivated(activated)
    }

    fun setDarkTheme(activated: Boolean) {
        userTracker.userContext
            .getSystemService(UiModeManager::class.java)
            ?.setNightModeActivated(activated)
    }

    private fun colorDisplayManager(): ColorDisplayManager? =
        userTracker.userContext.getSystemService(ColorDisplayManager::class.java)
}
