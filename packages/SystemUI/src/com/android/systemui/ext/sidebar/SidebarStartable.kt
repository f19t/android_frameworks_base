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

package com.android.systemui.ext.sidebar

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.RectF
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserHandle
import android.view.WindowManager
import com.android.internal.util.ScreenshotHelper
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.ext.ExtFeatureSettings
import com.android.systemui.res.R
import com.android.systemui.screenrecord.ScreenRecordUxController
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.notifcollection.CommonNotifCollection
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.wm.shell.ext.freeform.ExtFreeformBridge
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 小窗与侧边栏的系统启动入口：
 * - 引用 config_ext_freeform / config_ext_sidebar 布尔资源防裁剪；
 * - 管理侧边栏窗口显示与锁屏隐藏；
 * - 接收 ExtSettings 配置更新广播（受 STATUS_BAR 保护）与 Launcher3 上滑迷你广播；
 * - 同进程转发新通知给贴边新消息气泡。
 */
@SysUISingleton
class SidebarStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    @Main private val mainHandler: Handler,
    private val featureSettings: ExtFeatureSettings,
    private val keyguardStateController: KeyguardStateController,
    private val notifCollection: CommonNotifCollection,
    private val screenRecordUxController: ScreenRecordUxController,
) : CoreStartable {

    private val config = SidebarConfig(context)
    private lateinit var window: SidebarWindow
    private val screenshotHelper = ScreenshotHelper(context)

    private val controlReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    SidebarConfig.ACTION_UPDATE_SIDEBAR_CONFIG -> config.applyBroadcast(intent)
                    ACTION_ENTER_MINI_FROM_GESTURE -> {
                        val taskId = intent.getIntExtra(EXTRA_TASK_ID, -1)
                        if (taskId == -1) return
                        val hasRect = intent.getBooleanExtra(EXTRA_HAS_RECT, false)
                        val rect =
                            if (hasRect) {
                                RectF(
                                    intent.getFloatExtra(EXTRA_LEFT, 0f),
                                    intent.getFloatExtra(EXTRA_TOP, 0f),
                                    intent.getFloatExtra(EXTRA_RIGHT, 0f),
                                    intent.getFloatExtra(EXTRA_BOTTOM, 0f),
                                )
                            } else {
                                null
                            }
                        ExtFreeformBridge.enterMiniFromGesture(taskId, rect)
                    }
                    ACTION_OPEN_TASK_FREEFORM -> {
                        val taskId = intent.getIntExtra(EXTRA_TASK_ID, -1)
                        if (taskId != -1) {
                            ExtFreeformBridge.openTaskInFreeform(taskId)
                        }
                    }
                }
            }
        }

    private val notifListener =
        object : NotifCollectionListener {
            override fun onEntryAdded(entry: NotificationEntry) = forwardBubble(entry)

            override fun onEntryUpdated(entry: NotificationEntry) = forwardBubble(entry)

            private fun forwardBubble(entry: NotificationEntry) {
                val n = entry.sbn.notification
                if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
                val extras = n.extras ?: return
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ExtFreeformBridge.notifyPosted(entry.sbn.packageName, title, text)
            }
        }

    override fun start() {
        // 引用两个登记布尔资源，防止编译裁剪；ExtSettings 据此判断开关是否可用
        val freeformIntegrated = context.resources.getBoolean(R.bool.config_ext_freeform)
        val sidebarIntegrated = context.resources.getBoolean(R.bool.config_ext_sidebar)
        if (!freeformIntegrated && !sidebarIntegrated) return

        val wm = context.getSystemService(WindowManager::class.java) ?: return
        window =
            SidebarWindow(
                context = context,
                windowManager = wm,
                onOpenApp = { pkg -> ExtFreeformBridge.openPackageInFreeform(pkg) },
                onToolIslandCapture = {
                    // 等待侧边栏面板收起后再截取真实屏幕
                    mainHandler.postDelayed({
                        val intent =
                            Intent(ACTION_ISLAND_CAPTURE).setPackage(ISLAND_PACKAGE)
                        context.sendBroadcastAsUser(
                            intent,
                            UserHandle.CURRENT,
                            "android.permission.INTERNAL_SYSTEM_WINDOW",
                        )
                    }, 220L)
                },
                onToolScreenshot = {
                    mainHandler.postDelayed({
                        screenshotHelper.takeScreenshot(
                            WindowManager.TAKE_SCREENSHOT_FULLSCREEN,
                            WindowManager.ScreenshotSource.SCREENSHOT_GLOBAL_ACTIONS,
                            mainHandler,
                            null,
                        )
                    }, 220L)
                },
                onToolRecord = {
                    mainHandler.postDelayed({
                        try {
                            screenRecordUxController.createScreenRecordDialog { /* default */ }.show()
                        } catch (_: Exception) {
                        }
                    }, 180L)
                },
                onToolLock = {
                    context
                        .getSystemService(PowerManager::class.java)
                        ?.goToSleep(SystemClock.uptimeMillis())
                },
                onTransfer = {
                    val intent = Intent().setClassName(
                        TRANSFER_PACKAGE, "$TRANSFER_PACKAGE.TransferActivity"
                    ).putExtra("left", !config.settings.value.isRight)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (!keyguardStateController.isShowing) {
                        try {
                            context.startActivityAsUser(intent, UserHandle.CURRENT)
                        } catch (_: SecurityException) {
                            // The target may be unavailable in a restricted user.
                        } catch (_: android.content.ActivityNotFoundException) {
                            // Older builds may not yet contain ExtTransfer.
                        }
                    }
                },
                onEdit = {
                    val intent =
                        Intent(ACTION_FREEFORM_SETTINGS)
                            .setPackage(SETTINGS_PACKAGE)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivityAsUser(intent, UserHandle.CURRENT)
                    } catch (_: Exception) {
                    }
                },
            )

        val filter =
            IntentFilter().apply {
                addAction(SidebarConfig.ACTION_UPDATE_SIDEBAR_CONFIG)
                addAction(ACTION_ENTER_MINI_FROM_GESTURE)
                addAction(ACTION_OPEN_TASK_FREEFORM)
            }
        context.registerReceiverAsUser(
            controlReceiver,
            UserHandle.ALL,
            filter,
            "android.permission.STATUS_BAR",
            mainHandler,
            Context.RECEIVER_EXPORTED,
        )

        notifCollection.addCollectionListener(notifListener)

        if (!sidebarIntegrated) return
        if (context.resources.getBoolean(R.bool.config_ext_sidebar_transfer)) {
            scope.launch {
                combine(
                    featureSettings.isEnabled(KEY_SIDEBAR),
                    featureSettings.isEnabled("ext_sidebar_transfer"),
                    featureSettings.isEnabled("ext_sidebar_history"),
                ) { sidebar, transfer, history -> (sidebar && transfer) to history }
                    .collect { (enabled, _) ->
                        window.transferEnabled = enabled
                        // Receiver rereads its own user's flags before clearing data or updating share.
                        context.sendBroadcastAsUser(
                            Intent("org.f19t.transfer.SYNC")
                                .setClassName(TRANSFER_PACKAGE, "$TRANSFER_PACKAGE.SyncReceiver"),
                            UserHandle.CURRENT,
                        )
                    }
            }
        }
        val keyguardShowing = callbackFlow {
            val cb =
                object : KeyguardStateController.Callback {
                    override fun onKeyguardShowingChanged() {
                        trySend(keyguardStateController.isShowing)
                    }
                }
            keyguardStateController.addCallback(cb)
            trySend(keyguardStateController.isShowing)
            awaitClose { keyguardStateController.removeCallback(cb) }
        }

        scope.launch {
            config.settings.collect { settings -> window.updateSettings(settings) }
        }
        scope.launch {
            combine(
                    featureSettings.isEnabled(KEY_SIDEBAR),
                    keyguardShowing,
                ) { enabled, locked ->
                    enabled && !locked
                }
                .collect { visible -> window.setVisible(visible) }
        }
    }

    companion object {
        private const val TRANSFER_PACKAGE = "org.f19t.transfer"
        private const val KEY_SIDEBAR = "ext_sidebar"
        private const val ISLAND_PACKAGE = "org.f19t.island"
        private const val SETTINGS_PACKAGE = "org.f19t.settings"
        private const val ACTION_ISLAND_CAPTURE = "org.f19t.island.action.CAPTURE_GESTURE"
        private const val ACTION_FREEFORM_SETTINGS = "org.f19t.settings.action.FREEFORM_SETTINGS"

        const val ACTION_ENTER_MINI_FROM_GESTURE =
            "com.android.systemui.ext.ACTION_ENTER_MINI_FROM_GESTURE"
        const val ACTION_OPEN_TASK_FREEFORM = "com.android.systemui.ext.ACTION_OPEN_TASK_FREEFORM"
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_HAS_RECT = "has_rect"
        const val EXTRA_LEFT = "left"
        const val EXTRA_TOP = "top"
        const val EXTRA_RIGHT = "right"
        const val EXTRA_BOTTOM = "bottom"
    }
}

@Module
interface ExtSidebarModule {
    @Binds
    @IntoMap
    @ClassKey(SidebarStartable::class)
    fun bindSidebarStartable(startable: SidebarStartable): CoreStartable
}
