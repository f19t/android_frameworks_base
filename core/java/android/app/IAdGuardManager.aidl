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

import android.app.AdGuardApp;
import android.app.AdGuardPage;

/**
 * 广告拦截。open 和 report 供应用自己的进程调用，其余只供设置 App 调用。
 *
 * @hide
 */
interface IAdGuardManager {
    /** 当前用户和工作资料、克隆空间里，已经添加和可以添加的应用。 */
    List<AdGuardApp> getApps();

    /** 应用已卸载时为 null。 */
    @nullable AdGuardApp getApp(String packageName, int userId);

    /**
     * 按 listed 添加或移除，并保存 skip、close、shake 和 jump，忽略其他字段。重新设置会解除闪退后的停用。
     * 移除时标记和记录一起删除。
     */
    void setApp(in AdGuardApp app);

    void removeMark(String packageName, int userId, String id);

    /** decision 为 JUMP_ASK 时删除记住的选择。 */
    void setJump(String packageName, int userId, String target, int decision);

    /** 以后不再像这一条记录那样处理。 */
    void undo(String packageName, int userId, long logId);

    /** 查找当前屏幕上能点的按钮，最多等 2 秒。前台不是应用时为 null。 */
    @nullable AdGuardPage findButtons();

    /** 点一下 findButtons 结果里的第几个，约半秒后返回它是不是消失了。 */
    boolean clickButton(int index);

    /** 以后自动点它。应用不在名单里时会加进来，但不打开其他几项。 */
    void saveButton(int index);

    /** 回答一次跳转询问。 */
    void answerJump(int id, boolean open, boolean remember);

    /**
     * 应用打开或切回前台。
     *
     * @param cold 进程启动后的第一次
     * @return 最新的设置，不需要处理时为 null
     */
    @nullable String open(boolean cold);

    /** action 为 0 表示即将点击，用来判断随后的闪退是否与它有关；其余为 AdGuardApp.ACTION_*。 */
    oneway void report(int action, String key);
}
