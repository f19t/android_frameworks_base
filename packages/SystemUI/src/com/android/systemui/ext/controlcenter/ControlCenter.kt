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

import android.content.Context
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.android.compose.animation.scene.ElementKey
import com.android.systemui.CoreStartable
import com.android.systemui.animation.Expandable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.ext.ExtFeatureSettings
import com.android.systemui.qs.tiles.dialog.ExtInternetDialogBridge
import com.android.systemui.res.R
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import java.lang.ref.WeakReference
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 控制中心样式与系统通知面板的连接处，只在主线程使用。
 *
 * 负责控制中心展开后的布局、顶部栏时钟/日期过渡与二级弹窗分流；左右分区下拉与隐藏收起态磁贴
 * 由独立的通知与控制中心分离功能（ext_split_shade）负责。
 */
object ControlCenter {
    const val KEY = "ext_control_center"

    /** 内容的标识。用自己的标识，避免套用系统快捷设置的淡入和位移动画。 */
    val ContentKey = ElementKey("ExtControlCenter")

    @JvmStatic
    var enabled by mutableStateOf(false)
        internal set

    @Volatile internal var internetDialogOpener: ((Boolean, Boolean, Expandable?) -> Boolean)? = null
    @Volatile internal var bluetoothDialogOpener: ((Expandable?) -> Boolean)? = null

    @JvmStatic
    fun openInternetDialog(
        canConfigWifi: Boolean,
        aboveStatusBar: Boolean,
        expandable: Expandable?,
    ): Boolean = internetDialogOpener?.invoke(canConfigWifi, aboveStatusBar, expandable) == true

    @JvmStatic
    fun openBluetoothDialog(expandable: Expandable?): Boolean =
        bluetoothDialogOpener?.invoke(expandable) == true

    /**
     * 控制中心有自己的时间和日期，顶部栏只保留状态图标，并停在收起时的一行布局。
     *
     * @return 顶部栏应当使用的展开程度
     */
    @JvmStatic
    fun updateHeader(panelView: View, expansion: Float): Float {
        if (!enabled && header == null) return expansion
        // 每帧都会调用，找到后记住
        val header =
            header?.get()?.takeIf { it.isAttachedToWindow }
                ?: panelView.rootView
                    .findViewById<View>(R.id.split_shade_status_bar)
                    ?.also { header = WeakReference(it) }
        // transitionAlpha 与顶部栏自己的透明度动画互不影响
        val alpha = if (enabled) (1f - expansion * 2f).coerceIn(0f, 1f) else 1f
        header?.findViewById<View>(R.id.clock)?.transitionAlpha = alpha
        header?.findViewById<View>(R.id.date)?.transitionAlpha = alpha
        return if (enabled) 0f else expansion
    }

    private var header: WeakReference<View>? = null
}

/** 读取开关，注册二级弹窗分流，并确认系统包含控制中心。 */
@SysUISingleton
class ControlCenterStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    private val settings: ExtFeatureSettings,
    private val extInternetDialogBridge: ExtInternetDialogBridge,
    private val extBluetoothDialogController: ExtBluetoothDialogController,
) : CoreStartable {
    override fun start() {
        // 设置 App 靠这个资源判断系统是否包含控制中心，在这里引用一次，避免编译时当作无用资源删掉
        if (!context.resources.getBoolean(R.bool.config_ext_control_center)) return
        ControlCenter.internetDialogOpener = extInternetDialogBridge::show
        ControlCenter.bluetoothDialogOpener = extBluetoothDialogController::show
        scope.launch {
            settings.isEnabled(ControlCenter.KEY).collect { ControlCenter.enabled = it }
        }
    }
}

@Module
interface ExtControlCenterModule {
    @Binds
    @IntoMap
    @ClassKey(ControlCenterStartable::class)
    fun bindControlCenterStartable(startable: ControlCenterStartable): CoreStartable
}
