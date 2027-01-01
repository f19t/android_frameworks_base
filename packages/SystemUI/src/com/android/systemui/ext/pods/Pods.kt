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

package com.android.systemui.ext.pods

import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.android.systemui.res.R

/** 连着的 AirPods。耳机还没报告的项为 null。 */
@Immutable
data class Pods(
    val name: String,
    val address: String,
    /** 声音正从它播放。 */
    val isActive: Boolean,
    val channel: PodsChannel = PodsChannel.CONNECTING,
    val mode: PodsMode? = null,
    /** 戴着几只。 */
    val inEar: Int? = null,
    val conversationAwareness: Boolean? = null,
    /** 0 到 1，越大降噪越多。 */
    val adaptiveStrength: Float? = null,
    /** 没有的部件表示耳机还没报告。 */
    val batteries: Map<PodsPart, PodsBattery> = emptyMap(),
) {
    val isReady: Boolean
        get() = channel == PodsChannel.READY

    /** 没有降噪的型号不会报告模式。还没连上时不知道型号，先当作有。 */
    val hasModes: Boolean
        get() = mode != null || !isReady

    val hasConversationAwareness: Boolean
        get() = conversationAwareness != null || !isReady

    /** 左右耳中电量较低的一只。 */
    val lowestBattery: PodsBattery?
        get() = listOfNotNull(batteries[PodsPart.LEFT], batteries[PodsPart.RIGHT])
            .filter { it.level != null }
            .minByOrNull { it.level!! }

    val lowestLevel: Int?
        get() = lowestBattery?.level

    /** 用 ExtPods 发来的数据替换耳机状态，约定见 ExtPods 的 PodsMessages.kt。 */
    internal fun withState(data: Bundle): Pods =
        copy(
            channel =
                PodsChannel.entries.firstOrNull { it.name == data.getString("channel") }
                    ?: PodsChannel.UNAVAILABLE,
            mode = data.intOrNull("mode")?.let { code -> PodsMode.entries.find { it.code == code } },
            inEar = data.intOrNull("in_ear"),
            conversationAwareness =
                if (data.containsKey("conversation_awareness")) {
                    data.getBoolean("conversation_awareness")
                } else {
                    null
                },
            // 0 放入最多环境声，100 降噪最多，来自 LibrePods 的协议文档，还没在真机上确认
            adaptiveStrength = data.intOrNull("adaptive_strength")?.let { it / 100f },
            batteries =
                buildMap {
                    for (part in PodsPart.entries) {
                        val level = data.intOrNull(part.key) ?: continue
                        put(
                            part,
                            PodsBattery(
                                level = level.takeIf { it in 0..100 },
                                isCharging = data.getBoolean(part.key + "_charging"),
                            ),
                        )
                    }
                },
        )

    /** 控制通道断开，只知道耳机还连着。 */
    internal fun withoutState() = Pods(name, address, isActive)

    private fun Bundle.intOrNull(key: String) = if (containsKey(key)) getInt(key) else null
}

/** 名称与 ExtPods 的 Channel 一致。 */
enum class PodsChannel {
    CONNECTING,
    READY,
    UNAVAILABLE,
}

enum class PodsMode(val code: Int, @DrawableRes val icon: Int, @StringRes val label: Int) {
    TRANSPARENCY(3, R.drawable.ic_ext_pods_transparency, R.string.ext_pods_transparency),
    ADAPTIVE(4, R.drawable.ic_ext_pods_adaptive, R.string.ext_pods_adaptive),
    NOISE_CANCELLATION(2, R.drawable.ic_ext_pods_nc, R.string.ext_pods_noise_cancellation),
    /** 耳机只戴一只等情况下自己切换，不提供选择。 */
    OFF(1, R.drawable.ic_ext_pods_nc, R.string.ext_pods_mode_off);

    companion object {
        /** 可以选择的模式，按降噪程度从小到大。 */
        val Choices = listOf(TRANSPARENCY, ADAPTIVE, NOISE_CANCELLATION)
    }
}

enum class PodsPart(val key: String, @StringRes val label: Int) {
    LEFT("left", R.string.ext_pods_left),
    RIGHT("right", R.string.ext_pods_right),
    CASE("case", R.string.ext_pods_case),
}

/** @param level 0 到 100，没有连上时为 null。 */
@Immutable
data class PodsBattery(val level: Int?, val isCharging: Boolean) {
    val isLow: Boolean
        get() = level != null && level < LOW_LEVEL && !isCharging

    private companion object {
        const val LOW_LEVEL = 20
    }
}
