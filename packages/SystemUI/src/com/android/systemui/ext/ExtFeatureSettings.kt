/*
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

package com.android.systemui.ext

import android.provider.Settings
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.shared.settings.data.repository.SecureSettingsRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 读取自己的设置 App 写入 [Settings.Secure] 的功能开关。
 *
 * 总开关不为 0 且功能开关为 1 时功能才生效。设置改动和切换用户时都会重新发出结果。
 */
@SysUISingleton
class ExtFeatureSettings
@Inject
constructor(private val secureSettingsRepository: SecureSettingsRepository) {

    fun isEnabled(featureKey: String): Flow<Boolean> =
        combine(
                secureSettingsRepository.intSetting(KEY_FEATURES_ENABLED, 1),
                secureSettingsRepository.intSetting(featureKey, 0),
            ) { featuresEnabled, featureEnabled ->
                featuresEnabled != 0 && featureEnabled == 1
            }
            .distinctUntilChanged()

    companion object {
        private const val KEY_FEATURES_ENABLED = "ext_features_enabled"

        const val KEY_APP_VOLUME = "ext_app_volume"
    }
}
