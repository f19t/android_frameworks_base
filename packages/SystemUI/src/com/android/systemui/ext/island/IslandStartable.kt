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
import android.content.Intent
import android.content.IntentFilter
import android.view.Display
import androidx.compose.runtime.snapshotFlow
import com.android.app.displaylib.PerDisplayRepository
import com.android.systemui.CoreStartable
import com.android.systemui.broadcast.BroadcastDispatcher
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.display.dagger.SystemUIDisplaySubcomponent
import com.android.systemui.ext.island.ui.IslandUiState
import com.android.systemui.res.R
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.statusbar.window.StatusBarWindowStateListener
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * 灵动岛的入口：把活动和系统状态送进界面，决定窗口什么时候出现。
 *
 * 只在主屏幕显示。锁屏、通知面板打开、状态栏隐藏时不显示。
 */
@SysUISingleton
@OptIn(ExperimentalCoroutinesApi::class)
class IslandStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    private val interactor: IslandInteractor,
    private val expansion: IslandExpansion,
    private val displaySubcomponents: PerDisplayRepository<SystemUIDisplaySubcomponent>,
    private val shadeInteractor: ShadeInteractor,
    private val keyguardStateController: KeyguardStateController,
    private val broadcastDispatcher: BroadcastDispatcher,
) : CoreStartable {
    private val state = IslandUiState()
    /** 第一次需要显示时才创建。 */
    private var window: IslandWindow? = null

    override fun start() {
        // 设置 App 靠这个资源判断系统是否包含灵动岛，在这里引用一次，避免编译时当作无用资源删掉
        if (!context.resources.getBoolean(R.bool.config_ext_island)) return

        scope.launch {
            interactor.enabled.collect { enabled ->
                IslandStatusBarSpace.replacesChips.value = enabled
                if (!enabled) window?.remove()
            }
        }
        scope.launch {
            snapshotFlow { state.expanded }.collect { expansion.expanded.value = it }
        }
        scope.launch {
            interactor.items.collect { items ->
                state.items = items
                if (items.isEmpty()) {
                    window?.setExpanded(false)
                    // 只是临时隐藏时保留空位，免得状态栏图标来回跳
                    IslandStatusBarSpace.update(0, 0)
                }
                showIfNeeded()
            }
        }
        scope.launch {
            // 开关关闭时不监听
            interactor.enabled
                .flatMapLatest { if (it) canShow() else flowOf(false) }
                .distinctUntilChanged()
                .collect { visible ->
                    state.visible = visible
                    if (!visible) window?.setExpanded(false)
                    // 锁屏时立即移除，退场动画会把内容露在锁屏上
                    if (keyguardStateController.isShowing) window?.remove()
                    showIfNeeded()
                }
        }
        scope.launch {
            interactor.enabled
                .flatMapLatest { if (it) shadeInteractor.anyExpansion else flowOf(0f) }
                .collect {
                    state.shadeExpansion = it
                    if (it > 0f) window?.setExpanded(false)
                }
        }
        scope.launch {
            interactor.enabled
                .flatMapLatest { if (it) closeSystemDialogs() else flowOf(Unit) }
                .collect { window?.setExpanded(false) }
        }
    }

    private fun showIfNeeded() {
        if (!state.visible || state.items.isEmpty()) {
            window?.cleanUpLater()
            return
        }
        val target = window ?: IslandWindow(context, state).also { window = it }
        target.showIfNeeded()
    }

    private fun canShow(): Flow<Boolean> {
        val display = displaySubcomponents[Display.DEFAULT_DISPLAY] ?: return flowOf(false)
        val statusBarWindow = display.statusBarWindowStateController
        val statusBarShowing = callbackFlow {
            val listener = StatusBarWindowStateListener { trySend(statusBarWindow.windowIsShowing()) }
            statusBarWindow.addListener(listener)
            trySend(statusBarWindow.windowIsShowing())
            awaitClose { statusBarWindow.removeListener(listener) }
        }
        val keyguardShowing = callbackFlow {
            val callback =
                object : KeyguardStateController.Callback {
                    override fun onKeyguardShowingChanged() {
                        trySend(keyguardStateController.isShowing)
                    }
                }
            keyguardStateController.addCallback(callback)
            trySend(keyguardStateController.isShowing)
            awaitClose { keyguardStateController.removeCallback(callback) }
        }
        return combine(
            display.statusBarVisibilityInteractor.canShowOngoingActivityChips,
            statusBarShowing,
            keyguardShowing,
        ) { allowed, showing, locked ->
            // 应用盖在锁屏上面时（例如锁屏来电）也算锁着，不显示通知内容
            allowed && showing && !locked
        }
    }

    /** 按主屏键、最近任务或锁屏时收起卡片。 */
    private fun closeSystemDialogs(): Flow<Unit> =
        broadcastDispatcher.broadcastFlow(IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
}

@Module
interface ExtIslandModule {
    @Binds
    @IntoMap
    @ClassKey(IslandStartable::class)
    fun bindIslandStartable(startable: IslandStartable): CoreStartable
}
