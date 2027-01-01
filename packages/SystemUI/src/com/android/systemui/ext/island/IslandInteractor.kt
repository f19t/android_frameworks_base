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

package com.android.systemui.ext.island

import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.ext.ExtFeatureSettings
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/** 把各个来源合成一份按重要程度排好的列表。开关关闭时不监听任何来源。 */
@SysUISingleton
@OptIn(ExperimentalCoroutinesApi::class)
class IslandInteractor
@Inject
constructor(
    @Background scope: CoroutineScope,
    settings: ExtFeatureSettings,
    ongoing: IslandOngoingSource,
    media: IslandMediaSource,
    device: IslandDeviceSource,
    pods: IslandPodsSource,
) {
    val enabled: StateFlow<Boolean> =
        settings.isEnabled(KEY).stateIn(scope, SharingStarted.Eagerly, false)

    val items: Flow<List<IslandItem>> =
        enabled.flatMapLatest { on ->
            if (on) {
                combine(
                    listOf(
                        device.charging,
                        device.headset,
                        pods.pods,
                        ongoing.calls,
                        ongoing.projections,
                        ongoing.liveUpdates,
                        media.media,
                        device.torch,
                    )
                ) { lists ->
                    lists.flatMap { it }.sortedBy { it.kind }
                }
            } else {
                flowOf(emptyList())
            }
        }

    companion object {
        const val KEY = "ext_island"
    }
}
