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
 * 国内推送（xmsf 代发通知、Level 0/1 属性伪装与墓碑联动）管理接口。
 * 仅平台签名调用。
 * @hide
 */
interface IPushManager {
    /** 当前功能是否生效（受 ext_features_enabled 与 ext_push 双重控制）。 */
    boolean isActive();

    /** 是否已安装系统版 com.xiaomi.xmsf。 */
    boolean isXmsfInstalled();

    /** 是否已配置证书指纹且至少有一个用户的系统版 xmsf 通过签名校验。 */
    boolean isXmsfVerified();

    /** 返回已配置的应用规则列表。 */
    List<PushApp> getApps();

    /** 新增或更新应用规则。对受保护包名或超出 Level 1 的级别抛出异常。 */
    void setAppRule(String packageName, int userId, boolean allowDelegate, int spoofLevel);

    /** 移除应用规则；若原本开启了伪装则停止目标进程以生效。 */
    void removeApp(String packageName, int userId);

    /** 是否属于硬保护名单（银行、支付及系统关键包，禁止伪装）。 */
    boolean isProtectedPackage(String packageName);
}
