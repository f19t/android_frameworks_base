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

import android.content.Context
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.ext.pods.Pods
import com.android.systemui.ext.pods.PodsClient
import com.android.systemui.ext.pods.PodsMode
import com.android.systemui.res.R
import com.android.systemui.util.time.SystemClock
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart

/** 卡片是否展开着。由 [IslandStartable] 更新，只提示几秒的活动靠它避免在操作时消失。 */
@SysUISingleton
class IslandExpansion @Inject constructor() {
    val expanded = MutableStateFlow(false)
}

/** AirPods：刚连接时提示电量，用耳机柄切换模式时提示新模式。卡片里可以切换模式。 */
@SysUISingleton
@OptIn(ExperimentalCoroutinesApi::class)
class IslandPodsSource
@Inject
constructor(
    @Application private val context: Context,
    @Background private val backgroundDispatcher: CoroutineDispatcher,
    private val client: PodsClient,
    private val expansion: IslandExpansion,
    private val systemClock: SystemClock,
) {
    val pods: Flow<List<IslandItem>> =
        flow {
                val prompts = PodsPrompts(systemClock.elapsedRealtime(), client::isModeRequested)
                client.pods.collect { pods ->
                    prompts.next(pods, systemClock.elapsedRealtime())?.let { emit(it) }
                }
            }
            .flatMapLatest { prompt ->
                if (prompt == PodsPrompt.NONE) {
                    flowOf(emptyList())
                } else {
                    combine(client.pods, showing()) { pods, showing ->
                        if (showing && pods != null) listOf(item(pods, prompt)) else emptyList()
                    }
                }
            }
            .onStart { emit(emptyList()) }
            .flowOn(backgroundDispatcher)

    /** 几秒后收起。点开了卡片就等用户关上。 */
    private fun showing(): Flow<Boolean> = flow {
        emit(true)
        delay(TRANSIENT_MS)
        expansion.expanded.first { !it }
        emit(false)
    }

    private fun item(pods: Pods, prompt: PodsPrompt): IslandItem {
        // 提示期间又切到“关闭”时，没有可以显示的模式，改回显示电量
        val mode = pods.mode?.takeIf { it in PodsMode.Choices }
        val showMode = prompt == PodsPrompt.MODE && mode != null
        return IslandItem(
            key = "pods:${pods.address}",
            kind = IslandKind.Headset,
            icon = IslandIcon.Symbol(if (showMode) mode!!.icon else R.drawable.ic_ext_pods),
            trailing = if (showMode) IslandText.Plain(context.getString(mode!!.label)) else null,
            title = pods.name,
            subtitle = context.getString(R.string.ext_pods_connected),
            pods =
                IslandPods(
                    pill = if (showMode) null else pods.lowestBattery,
                    batteries = pods.batteries,
                    mode = mode,
                    onSelectMode =
                        if (pods.isReady && pods.mode != null) {
                            { choice ->
                                if (choice != client.pods.value?.mode) client.setMode(choice)
                            }
                        } else {
                            null
                        },
                ),
            iconTint = IslandColors.Blue,
        )
    }

    private companion object {
        const val TRANSIENT_MS = 5_000L
    }
}

internal enum class PodsPrompt {
    /** 收起。 */
    NONE,
    CONNECTED,
    MODE,
}

/**
 * 根据耳机状态的变化决定要不要提示。
 *
 * @param startedAt 开始监听的时间。系统界面刚启动时已经连着的耳机不算新连接。
 * @param isModeRequested 刚在手机上选过模式，这时的变化不提示。
 */
internal class PodsPrompts(
    private val startedAt: Long,
    private val isModeRequested: () -> Boolean,
) {
    private var address: String? = null
    private var announced = false
    private var mode: PodsMode? = null
    private var inEar: Int? = null
    private var wearingChangedAt = Long.MIN_VALUE / 2

    /** @return 为 null 时保持原样 */
    fun next(pods: Pods?, now: Long): PodsPrompt? {
        if (pods?.address != address) {
            address = pods?.address
            announced = pods != null && now - startedAt < STARTUP_MS
            mode = null
            inEar = null
            wearingChangedAt = Long.MIN_VALUE / 2
            if (pods == null) return PodsPrompt.NONE
        }
        if (pods == null) return null

        if (pods.inEar != null && pods.inEar != inEar) {
            if (inEar != null) wearingChangedAt = now
            inEar = pods.inEar
        }
        val newMode = pods.mode
        val oldMode = mode
        // 控制通道重连时会短暂没有模式，不算变化
        if (newMode != null) mode = newMode

        if (!announced) {
            if (pods.lowestLevel == null) return null
            announced = true
            return PodsPrompt.CONNECTED
        }
        if (newMode == null || oldMode == null || newMode == oldMode) return null
        if (isModeRequested()) return null
        // 摘戴耳机时它会自己切换，不是用户按的
        if (newMode == PodsMode.OFF || now - wearingChangedAt < WEARING_MS) return null
        return PodsPrompt.MODE
    }

    private companion object {
        const val STARTUP_MS = 5_000L
        const val WEARING_MS = 2_000L
    }
}
