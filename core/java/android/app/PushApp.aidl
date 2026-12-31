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
 * 单个应用的国内推送状态。只返回与默认不同、或收到过推送的应用。
 * @hide
 */
parcelable PushApp {
    String packageName;
    int userId;
    /** 用户设为不伪装。默认所有第三方应用都伪装成小米手机。 */
    boolean excluded;
    /** 开机以来最近一次由小米推送唤醒的时间（System.currentTimeMillis），0 表示没有。 */
    long lastPushTime;
}
