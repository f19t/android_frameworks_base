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
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.res.R
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject

/** 登记 Activity 页面视差转场资源，避免编译时当作无用资源裁剪。实际开关由 WM Shell 监听。 */
@SysUISingleton
class ActivityTransitionStartable
@Inject
constructor(@Application private val context: Context) : CoreStartable {
    override fun start() {
        context.resources.getBoolean(R.bool.config_ext_activity_transition)
    }
}

@Module
interface ExtActivityTransitionModule {
    @Binds
    @IntoMap
    @ClassKey(ActivityTransitionStartable::class)
    fun bindActivityTransitionStartable(startable: ActivityTransitionStartable): CoreStartable
}
