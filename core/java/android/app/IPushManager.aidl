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

package android.app;

import android.app.PushApp;

/**
 * 国内推送（xmsf 代发通知、按应用伪装成小米手机与墓碑联动）管理接口。
 * 仅平台签名调用。
 * @hide
 */
interface IPushManager {
    /** 没有安装 com.xiaomi.xmsf。 */
    const int XMSF_MISSING = 0;
    /** 已安装，但不是系统版或证书不符：能连接和注册，但系统不允许代发通知，墓碑也不放行。 */
    const int XMSF_UNVERIFIED = 1;
    /** 系统版且证书相符，全部功能可用。 */
    const int XMSF_VERIFIED = 2;

    /** 没有单独设置过，按应用支持的情况自动选择。 */
    const int CHANNEL_AUTO = 0;
    /** 小米推送：伪装成小米手机，由 xmsf 收消息和代发通知。 */
    const int CHANNEL_MI = 1;
    /** FCM：不伪装成小米，不能连接 xmsf，由谷歌服务投递。 */
    const int CHANNEL_FCM = 2;
    /** 不使用：按真实机型运行，不能连接 xmsf。给没带 FCM 的应用用。 */
    const int CHANNEL_OFF = 3;

    /** 当前功能是否生效（受 ext_features_enabled 与 ext_push 双重控制，默认都开启）。 */
    boolean isActive();

    /** 小米推送服务的状态，取值为 XMSF_*。 */
    int getXmsfState();

    /** 所有已安装的第三方应用，含双开和工作资料。 */
    List<PushApp> getApps();

    /** 单个应用的情况；系统应用、谷歌服务等不参与的返回 null。 */
    @nullable PushApp getApp(String packageName, int userId);

    /**
     * 设置接收方式，取值为 CHANNEL_*。实际方式有变化时停止该应用，重新打开后生效。
     * 同时视为已经回答过首次打开时的询问。
     */
    void setAppChannel(String packageName, int userId, int channel);
}
