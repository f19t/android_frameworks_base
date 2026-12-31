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
    /** 已安装，但不是系统版或证书不符：能收推送，通知显示在“推送服务”名下，墓碑也不放行。 */
    const int XMSF_UNVERIFIED = 1;
    /** 系统版且证书相符，全部功能可用。 */
    const int XMSF_VERIFIED = 2;

    /** 当前功能是否生效（受 ext_features_enabled 与 ext_push 双重控制）。 */
    boolean isActive();

    /** 小米推送服务的状态，取值为 XMSF_*。 */
    int getXmsfState();

    /** 返回设为不伪装，或开机以来收到过推送的应用。 */
    List<PushApp> getApps();

    /** 设置某个应用是否不伪装。有变化时停止该应用，重新打开后生效。 */
    void setAppExcluded(String packageName, int userId, boolean excluded);
}
