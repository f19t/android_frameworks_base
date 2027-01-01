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
 * 单个第三方应用的推送情况。
 * @hide
 */
parcelable PushApp {
    String packageName;
    int userId;
    /** 实际使用的接收方式，取值为 IPushManager.CHANNEL_*，不会是 CHANNEL_AUTO。 */
    int channel;
    /** 安装包里有小米推送的接收组件。 */
    boolean supportsMi;
    /** 安装包里有 FCM 的接收组件。 */
    boolean supportsFcm;
    /** 最近一次收到 FCM 消息的时间（System.currentTimeMillis），0 表示没有。小米推送的时间由 xmsf 提供。 */
    long lastFcmTime;
}
