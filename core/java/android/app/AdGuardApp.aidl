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

/**
 * 一个应用的广告拦截设置和记录。
 *
 * @hide
 */
@JavaDerive(toString=true)
parcelable AdGuardApp {
    /** 摇一摇：不处理、只在刚打开时拦、一直拦。 */
    const int SHAKE_OFF = 0;
    const int SHAKE_START = 1;
    const int SHAKE_ALWAYS = 2;

    /** 打开其他应用时：不处理、先问、不打开。 */
    const int JUMP_ALLOW = 0;
    const int JUMP_ASK = 1;
    const int JUMP_DENY = 2;

    const int ACTION_SKIP = 1;
    const int ACTION_CLOSE = 2;
    /** 点了用户标记过的按钮。 */
    const int ACTION_MARK = 3;
    const int ACTION_JUMP = 4;

    /** 用户标记过的关闭按钮。 */
    @JavaDerive(toString=true)
    parcelable Mark {
        String id;
        /** 所在页面的类名，不含包名。 */
        String page;
        /** 标记的时间，毫秒。 */
        long time;
    }

    /** 记住的跳转选择。 */
    @JavaDerive(toString=true)
    parcelable Jump {
        String target;
        /** JUMP_ALLOW 或 JUMP_DENY。 */
        int decision;
    }

    /** 一次处理。 */
    @JavaDerive(toString=true)
    parcelable Log {
        long id;
        /** ACTION_*。 */
        int action;
        long time;
        /** 只用于 ACTION_JUMP，被拦下的应用。 */
        @nullable String target;
        /** 已经撤销，以后不再这样处理。 */
        boolean undone;
    }

    String packageName;
    int userId;
    /** 是否在名单里。不在时，其余各项没有意义。 */
    boolean listed;
    /** 处理后连续闪退，已自动停用。 */
    boolean paused;
    boolean skip;
    boolean close;
    int shake;
    int jump;
    /** 近 7 天处理的次数。 */
    int count;
    /** 以下都是新的在前。 */
    Mark[] marks;
    Jump[] jumps;
    Log[] logs;
}
