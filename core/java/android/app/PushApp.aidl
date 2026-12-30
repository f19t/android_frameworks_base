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

/**
 * 单个应用的国内推送（小米推送代发与伪装级别）规则。
 * @hide
 */
parcelable PushApp {
    /** 级别 0：不伪装，仅提供 xmsf。 */
    const int SPOOF_NONE = 0;
    /** 级别 1：仅返回 MIUI 版本号属性，不改机型。 */
    const int SPOOF_MIUI_VERSION = 1;
    /** 级别 2：预留（品牌/厂商伪装，当前阶段拒绝设置，待实测确认后再评估）。 */
    const int SPOOF_XIAOMI_BRAND = 2;

    String packageName;
    int userId;
    boolean allowDelegate;
    int spoofLevel;
}
