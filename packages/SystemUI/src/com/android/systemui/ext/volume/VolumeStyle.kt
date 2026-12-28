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

package com.android.systemui.ext.volume

import android.content.Context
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

/**
 * 音量条和音量面板是否使用自己的样式。
 *
 * 每次打开音量条或面板时读取，修改开关后下一次打开生效。
 */
object VolumeStyle {
    const val KEY = "ext_volume_style"

    @Volatile
    var enabled = false
        internal set
}

/** 读取开关，并确认系统包含新样式。 */
@SysUISingleton
class VolumeStyleStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    private val settings: ExtFeatureSettings,
) : CoreStartable {
    override fun start() {
        // 设置 App 靠这个资源判断系统是否包含新样式，在这里引用一次，避免编译时当作无用资源删掉
        if (!context.resources.getBoolean(R.bool.config_ext_volume_style)) return
        scope.launch { settings.isEnabled(VolumeStyle.KEY).collect { VolumeStyle.enabled = it } }
    }
}

@Module
interface ExtVolumeStyleModule {
    @Binds
    @IntoMap
    @ClassKey(VolumeStyleStartable::class)
    fun bindVolumeStyleStartable(startable: VolumeStyleStartable): CoreStartable
}
