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

import android.content.Context
import com.android.compose.theme.ExtPlatformColors
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.ext.ExtFeatureSettings
import com.android.systemui.res.R
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 读取 ext_systemui_theme 开关并同步到 PlatformTheme 的配色覆盖。 */
@SysUISingleton
class SystemUiThemeStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    private val settings: ExtFeatureSettings,
) : CoreStartable {
    override fun start() {
        // 设置 App 靠这个资源判断系统是否包含该功能，在这里引用一次避免编译时被裁剪
        if (!context.resources.getBoolean(R.bool.config_ext_systemui_theme)) return
        scope.launch {
            settings.isEnabled(KEY).collect { ExtPlatformColors.enabled = it }
        }
    }

    private companion object {
        const val KEY = "ext_systemui_theme"
    }
}

@Module
interface ExtSystemUiThemeModule {
    @Binds
    @IntoMap
    @ClassKey(SystemUiThemeStartable::class)
    fun bindSystemUiThemeStartable(startable: SystemUiThemeStartable): CoreStartable
}
