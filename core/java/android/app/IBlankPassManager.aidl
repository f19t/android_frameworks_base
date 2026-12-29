/*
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

import android.app.BlankPassApp;

/**
 * 空白通行证：应用照常拿到权限，读到的却是空的。只允许系统和用平台密钥签名的应用调用，工作资料和克隆空间
 * 里的应用归主用户管理。
 *
 * @hide
 */
interface IBlankPassManager {
    /** 可以给空白的应用，以及已经在名单里的应用。功能开关关闭时也照常返回。 */
    List<BlankPassApp> getApps();

    /** 单个应用的当前状态，应用不存在时为 null。 */
    @nullable BlankPassApp getApp(String packageName, int userId);

    /**
     * 打开或关闭几项数据的空白。应用用不到的项目会忽略。
     *
     * 打开时先保存规则再授予权限；关闭时先收回权限再停止拦截，应用要重新申请。改动 ITEM_NO_SIM 会结束应用
     * 的进程。ITEM_NO_SIM 依赖 ITEM_PHONE：打开前者时一起打开后者，关闭后者时一起关闭前者。
     *
     * @param items BlankPassApp.ITEM_* 的组合
     * @throws IllegalArgumentException 应用不存在或不允许添加
     * @throws IllegalStateException 有权限没能收回，对应的项目仍然给空白
     */
    void setBlank(String packageName, int userId, int items, boolean blank);

    /** 清空指定应用的拦截读取计数。 */
    void clearReadCounts(String packageName, int userId);
}
