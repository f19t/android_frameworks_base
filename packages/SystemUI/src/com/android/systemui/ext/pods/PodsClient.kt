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

import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelUuid
import android.os.RemoteException
import android.util.Log
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.statusbar.policy.BluetoothController
import com.android.systemui.util.concurrency.DelayableExecutor
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import java.io.PrintWriter
import javax.inject.Inject

/**
 * AirPods 连上时绑定 ExtPods 的服务，断开后解绑。
 *
 * 系统界面是常驻进程，被它绑定的服务不会被冻结，所以 ExtPods 不需要常驻通知。
 *
 * 消息约定在 ExtPods 的 PodsMessages.kt，改动时两边要一起改。除了 [dump]，都在后台线程上运行。
 */
@SysUISingleton
class PodsClient
@Inject
constructor(
    @Application private val context: Context,
    @Background private val executor: DelayableExecutor,
    @Background looper: Looper,
    private val bluetoothController: BluetoothController,
) : CoreStartable {
    private val incoming =
        Messenger(
            Handler(looper) { message ->
                // 解绑后可能还有迟到的消息
                if (message.what == MSG_STATE && binding != null) state = message.data
                true
            }
        )

    private var binding: Binding? = null
    private var cancelRecheck: Runnable? = null

    /** 耳机的最新状态，没有连接时为 null。 */
    @Volatile private var state: Bundle? = null

    override fun start() {
        bluetoothController.addCallback(
            object : BluetoothController.Callback {
                override fun onBluetoothStateChange(enabled: Boolean) = scheduleUpdate()

                override fun onBluetoothDevicesChanged() = scheduleUpdate()
            }
        )
        scheduleUpdate()
    }

    private fun scheduleUpdate() =
        executor.execute {
            update()
            // 回调可能早于设备列表更新，过一会儿再核对一次
            cancelRecheck?.run()
            cancelRecheck = executor.executeDelayed({ update() }, RECHECK_MS)
        }

    private fun update() {
        val devices = connectedPods()
        val current = binding
        if (current != null && current.device in devices) return
        unbind()
        devices.firstOrNull()?.let(::bind)
    }

    /** 首次配对时服务列表可能晚到，到了之后会再收到设备变化的回调。 */
    private fun connectedPods(): List<BluetoothDevice> =
        bluetoothController.connectedDevices
            .filter { it.isConnectedA2dpDevice }
            .map { it.device }
            .filter { device -> device.uuids?.contains(PODS_UUID) == true }

    private fun bind(device: BluetoothDevice) {
        val new = Binding(device)
        binding = new
        val intent = Intent().setComponent(PODS_SERVICE)
        val bound =
            try {
                context.bindService(intent, Context.BIND_AUTO_CREATE, executor, new)
            } catch (e: SecurityException) {
                Log.w(TAG, "cannot bind", e)
                false
            }
        if (!bound) {
            Log.w(TAG, "ExtPods is not available")
            unbind()
        }
    }

    private fun unbind() {
        val old = binding ?: return
        binding = null
        state = null
        // 绑定失败时也要解绑，否则系统仍会保留这个连接
        context.unbindService(old)
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("bound=${binding != null}")
        // 逐项读取，Bundle 在读取前只显示大小
        state?.let { bundle ->
            for (key in bundle.keySet().sorted()) {
                @Suppress("DEPRECATION") pw.println("$key=${bundle.get(key)}")
            }
        }
    }

    private inner class Binding(val device: BluetoothDevice) : ServiceConnection {
        /** ExtPods 重启后也会再次调用，这时要重新告诉它连接哪个设备。 */
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (binding !== this) return
            val message = Message.obtain(null, MSG_CONNECT)
            message.data = Bundle().apply { putParcelable(KEY_DEVICE, device) }
            message.replyTo = incoming
            try {
                Messenger(service).send(message)
            } catch (_: RemoteException) {
                // 服务刚好退出，系统会重启它并再次回调
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (binding === this) state = null
        }

        /** ExtPods 更新后旧的绑定不会恢复，要重新绑定。 */
        override fun onBindingDied(name: ComponentName) {
            if (binding !== this) return
            unbind()
            scheduleUpdate()
        }
    }

    private companion object {
        const val TAG = "PodsClient"
        const val RECHECK_MS = 1_000L

        val PODS_UUID: ParcelUuid = ParcelUuid.fromString("74ec2172-0bad-4d01-8f77-997b2be0722a")
        val PODS_SERVICE = ComponentName("org.f19t.pods", "org.f19t.pods.PodsService")

        const val MSG_CONNECT = 1
        const val MSG_STATE = 100
        const val KEY_DEVICE = "device"
    }
}

@Module
interface ExtPodsModule {
    @Binds
    @IntoMap
    @ClassKey(PodsClient::class)
    fun bindPodsClient(client: PodsClient): CoreStartable
}
