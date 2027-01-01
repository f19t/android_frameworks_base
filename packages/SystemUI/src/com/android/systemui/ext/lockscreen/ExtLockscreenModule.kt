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

package com.android.systemui.ext.lockscreen

import com.android.systemui.CoreStartable
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.keyguard.ui.view.layout.sections.KeyguardSectionsModule.Companion.KEYGUARD_AMBIENT_INDICATION_AREA_SECTION
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Named

/** 锁屏样式，默认启用，没有开关。 */
@Module
interface ExtLockscreenModule {
    @Binds
    @IntoMap
    @ClassKey(LockscreenWallpaperMonitor::class)
    fun bindLockscreenWallpaperMonitor(monitor: LockscreenWallpaperMonitor): CoreStartable

    /** 系统留给厂商的空位，竖屏和分栏两种锁屏布局都会加载它。 */
    @Binds
    @Named(KEYGUARD_AMBIENT_INDICATION_AREA_SECTION)
    fun bindLockscreenSection(section: LockscreenSection): KeyguardSection
}
