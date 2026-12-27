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

package android.view;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.util.ArrayMap;
import android.webkit.WebView;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 广告拦截：在一个窗口的控件里找“跳过”、弹窗的关闭按钮和用户标记过的按钮。只查找，不点击。
 *
 * <p>只在窗口所在的主线程使用。
 */
final class AdGuardScanner {
    /** 控件太多时放弃，不拖慢应用。 */
    private static final int MAX_VIEWS = 4_000;
    private static final int MAX_BUTTONS = 200;
    private static final int MAX_PATH_LENGTH = 1_000;
    /** 关闭按钮的宽和高最多这么多 dp。 */
    private static final int MAX_CLOSE_SIZE_DP = 64;
    /** 能点的可能是文字外面的一层，向上最多找几层。 */
    private static final int MAX_PARENTS = 3;

    /** “跳过”前后可以有秒数、“广告”和分隔符，其他文字都不算，例如“跳过登录”。 */
    private static final Pattern SKIP = Pattern.compile(
            "(点击)?(\\d{1,2}[sS秒]?)?[|｜:：·]?(点击)?跳过(广告)?[|｜:：·]?(\\d{1,2}[sS秒]?)?[>＞》›]?");
    private static final int MAX_SKIP_LENGTH = 12;
    /** 只写了“跳过”、没有秒数和“广告”的，引导页和答题里也有，要有其他依据才算广告。 */
    private static final Pattern SURE_SKIP = Pattern.compile(".*(\\d|广告).*");
    private static final Pattern COUNTDOWN = Pattern.compile("\\d{1,2}[sS秒]?");
    private static final Pattern SPLASH_PAGE = Pattern.compile("(?i).*(splash|advert).*");

    /** 广告平台的类名开头：穿山甲、优量汇、快手、百度、Sigmob、京准通，以及常见的聚合平台。 */
    private static final String[] AD_CLASSES = {
            "com.bytedance.sdk.openadsdk.", "com.bytedance.msdk.", "com.bytedance.pangle.",
            "com.qq.e.", "com.kwad.", "com.baidu.mobads.", "com.sigmob.", "com.jd.ad.",
            "com.anythink.", "com.mbridge.", "com.windmill.", "com.beizi.",
    };

    /** 这几家的广告界面可能是看完才有奖励的视频，从类名分不出来。 */
    private static final String[] REWARD_CLASSES = {
            "com.sigmob.", "com.anythink.", "com.windmill.",
    };
    /** 用户点开广告后的介绍页和下载页，不是弹窗。 */
    private static final Pattern LANDING_PAGE =
            Pattern.compile("(?i).*(landing|web|browser|download|detail).*");

    /** 有的应用打包时把所有资源名都换成这一个，等于没有名字。 */
    private static final String OBFUSCATED_NAME = "0_resource_name_obfuscated";
    private static final int MAX_SHAPE_VIEWS = 60;

    private static final ArrayMap<Class<?>, Boolean> sAdClasses = new ArrayMap<>();

    /** 用户标记过的按钮。 */
    record Mark(String id, String page, boolean dialog, String name, String type, String path,
            String shape, int width, int height, int x, int y) {
        static Mark fromJson(JSONObject json) {
            return new Mark(json.optString("id"), json.optString("page"),
                    json.optBoolean("dialog"), json.optString("name"), json.optString("type"),
                    json.optString("path"), json.optString("shape"), json.optInt("w"),
                    json.optInt("h"), json.optInt("x"), json.optInt("y"));
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("page", page).put("dialog", dialog).put("name", name)
                    .put("type", type).put("path", path).put("shape", shape).put("w", width)
                    .put("h", height).put("x", x).put("y", y);
        }
    }

    /** 一个能点的区域。 */
    record Button(View view, Rect bounds, boolean guess, boolean large) {}

    private final View mRoot;
    private final int mArea;
    private final float mDensity;

    AdGuardScanner(View root) {
        mRoot = root;
        mArea = root.getWidth() * root.getHeight();
        mDensity = root.getResources().getDisplayMetrics().density;
    }

    //=================================================================
    // 查找

    /**
     * 开屏广告的“跳过”，返回能点的那一层。
     *
     * @param old 打开之前就在页面上的，不是广告
     */
    @Nullable
    View findSkip(String page, Set<View> old) {
        final List<View> skips = new ArrayList<>();
        final boolean[] ad = {SPLASH_PAGE.matcher(page).matches() || isAdClass(page)};
        forEach(view -> {
            if (isSkipView(view)) {
                if (!old.contains(view) && isVisible(view)) {
                    skips.add(view);
                }
            } else if (!ad[0] && isAdMark(view) && isVisible(view)) {
                ad[0] = true;
            }
        });
        for (View view : skips) {
            if (ad[0] || isSure(getText(view)) || isSure(view.getContentDescription())
                    || hasCountdown(view)) {
                final View button = getClickable(view);
                if (button != null) {
                    return button;
                }
            }
        }
        return null;
    }

    /** 当前页面上所有的“跳过”。窗口还没有显示时也能用。 */
    void collectSkips(Set<View> result) {
        final Consumer<View> action = view -> {
            if (isSkipView(view)) {
                result.add(view);
            }
        };
        final int[] left = {MAX_VIEWS};
        if (mRoot instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                visit(group.getChildAt(i), action, left);
            }
        }
    }

    private static boolean isSkipView(View view) {
        return isSkip(getText(view)) || isSkip(view.getContentDescription());
    }

    private static boolean isSure(@Nullable CharSequence text) {
        return isSkip(text) && SURE_SKIP.matcher(text.toString().replaceAll("\\s", "")).matches();
    }

    /** 旁边有单独显示的秒数。 */
    private static boolean hasCountdown(View view) {
        View child = view;
        for (int level = 0; level < 2 && child.getParent() instanceof ViewGroup parent; level++) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                final View other = parent.getChildAt(i);
                final CharSequence text = getText(other);
                if (text != null && other.getVisibility() == View.VISIBLE
                        && COUNTDOWN.matcher(text.toString().trim()).matches()) {
                    return true;
                }
            }
            child = parent;
        }
        return false;
    }

    static boolean isSkip(@Nullable CharSequence text) {
        if (text == null || text.length() > MAX_SKIP_LENGTH * 2) {
            return false;
        }
        final String compact = text.toString().replaceAll("\\s", "");
        return compact.length() <= MAX_SKIP_LENGTH && SKIP.matcher(compact).matches();
    }

    /** 广告弹窗的关闭按钮。必须既能确定是广告，又能确定是关闭按钮，而且是盖在页面上的弹窗。 */
    @Nullable
    View findClose(String page, boolean dialog) {
        final boolean adPage = !dialog && isAdClass(page);
        if (isReward(page) || (adPage && LANDING_PAGE.matcher(
                page.substring(page.lastIndexOf('.') + 1)).matches())) {
            return null;
        }
        final List<View> closes = new ArrayList<>();
        final List<View> ads = new ArrayList<>();
        final boolean[] stop = new boolean[1];
        forEach(view -> {
            final CharSequence text = getText(view);
            // 看完才有奖励的视频，提前关掉就没有奖励了。广告界面里整屏的网页是用户点开的介绍页。
            if ((text != null && text.length() < 30 && text.toString().contains("奖励"))
                    || (adPage && view instanceof WebView
                            && (long) view.getWidth() * view.getHeight() * 10 >= (long) mArea * 9)) {
                stop[0] = true;
            }
            if (isAdMark(view) && isVisible(view) && !isInList(view)) {
                ads.add(view);
            }
            if (isSmall(view) && isClickable(view) && isCloseName(view) && isVisible(view)
                    && !isInList(view)) {
                closes.add(view);
            }
        });
        if (stop[0]) {
            return null;
        }
        for (int i = closes.size() - 1; i >= 0; i--) {
            final View close = closes.get(i);
            if (adPage) {
                return close;
            }
            for (View ad : ads) {
                final View popup = getCommonParent(close, ad);
                if (popup != null && isPopup(popup, dialog)) {
                    return close;
                }
            }
        }
        return null;
    }

    /**
     * 是不是弹窗。普通页面也可能同时有广告和关闭按钮，区别是弹窗占一定面积、里面没有列表和输入框，不是单独窗口
     * 时还要盖住下面的页面。
     */
    private boolean isPopup(View view, boolean dialog) {
        if ((long) view.getWidth() * view.getHeight() * 5 < mArea) {
            return false;
        }
        final boolean[] page = new boolean[1];
        visit(view, child -> page[0] |= child instanceof EditText || isScrollable(child),
                new int[] {MAX_VIEWS});
        return !page[0] && (dialog || isAbovePage(view));
    }

    /** 同一层里，有先画的一块内容被它盖住。 */
    private boolean isAbovePage(View view) {
        final Rect bounds = getWindowBounds(view);
        for (View child = view; child != mRoot && child.getParent() instanceof ViewGroup parent;
                child = parent) {
            for (int i = 0; i < parent.indexOfChild(child); i++) {
                if (parent.getChildAt(i) instanceof ViewGroup below && below.getChildCount() > 0
                        && below.getVisibility() == View.VISIBLE) {
                    final Rect common = getWindowBounds(below);
                    if (common.intersect(bounds) && (long) common.width() * common.height() * 2
                            >= (long) bounds.width() * bounds.height()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Nullable
    View findMark(Mark mark, @Nullable String page, boolean dialog) {
        if (!mark.page.equals(page) || mark.dialog != dialog) {
            return null;
        }
        final View[] found = new View[1];
        forEach(view -> {
            if (found[0] == null && view.getClass().getName().equals(mark.type)
                    && getName(view).equals(mark.name) && isVisible(view) && isNear(mark, view)) {
                found[0] = view;
            }
        });
        return found[0];
    }

    /**
     * 有名字的按钮，大小和位置可以差得多一些；没有名字的，还要求在界面结构里的路径相同。周围的结构都要相同：登录、更新
     * 等弹窗常和广告弹窗用同一个关闭按钮。
     */
    private boolean isNear(Mark mark, View view) {
        final boolean named = !mark.name.isEmpty();
        final Mark actual = describe(view, mark.page, mark.dialog);
        final int size = named ? 30 : 20;
        final int position = named ? 200 : 100;
        return isClose(mark.width, actual.width, size) && isClose(mark.height, actual.height, size)
                && Math.abs(mark.x - actual.x) <= position
                && Math.abs(mark.y - actual.y) <= position
                && mark.shape.equals(actual.shape)
                && (named || mark.path.equals(actual.path));
    }

    private static boolean isClose(int expected, int actual, int percent) {
        return Math.abs(expected - actual) * 100 <= Math.max(expected, 8) * percent;
    }

    /** 列出当前能点的区域，供用户标记。被后画的整屏界面盖住的不算。 */
    List<Button> findButtons() {
        final List<View> views = new ArrayList<>();
        forEach(view -> {
            final Rect bounds = getBounds(view);
            if (bounds == null) {
                return;
            }
            final boolean full = (long) bounds.width() * bounds.height() * 10 >= (long) mArea * 9;
            if (full && (view.getBackground() != null || isClickable(view))) {
                views.clear();
            } else if (isClickable(view) && bounds.width() >= 8 * mDensity
                    && bounds.height() >= 8 * mDensity) {
                views.add(view);
            }
        });
        View guess = null;
        int best = 2;
        for (View view : views) {
            final int score = getCloseScore(view);
            // 一样像时选后画的，它在上面。
            if (score >= best) {
                best = score;
                guess = view;
            }
        }
        final List<Button> buttons = new ArrayList<>();
        // 按钮太多时，后画的在上面，优先保留。
        for (View view : views.subList(Math.max(0, views.size() - MAX_BUTTONS), views.size())) {
            final Rect bounds = getBounds(view);
            buttons.add(new Button(view, bounds, view == guess,
                    (long) bounds.width() * bounds.height() * 4 > mArea));
        }
        return buttons;
    }

    private int getCloseScore(View view) {
        if (!isSmall(view)) {
            return 0;
        }
        final CharSequence text = getText(view);
        int score = isCloseName(view) ? 4 : 0;
        if (text == null || text.length() == 0) {
            score++;
        }
        if (Math.abs(view.getWidth() - view.getHeight()) <= 4 * mDensity) {
            score++;
        }
        return score;
    }

    /** 对话框等窗口属于哪个界面，不知道时为 null。 */
    @Nullable
    Activity findActivity() {
        final Activity[] found = new Activity[1];
        forEach(view -> {
            for (Context context = view.getContext(); found[0] == null
                    && context instanceof ContextWrapper wrapper;
                    context = wrapper.getBaseContext()) {
                if (context instanceof Activity activity) {
                    found[0] = activity;
                }
            }
        });
        return found[0];
    }

    //=================================================================
    // 控件

    /** 用来在以后认出同一个按钮。不包含按钮上的文字。 */
    Mark describe(View view, String page, boolean dialog) {
        final StringBuilder path = new StringBuilder();
        View child = view;
        while (child != mRoot && child.getParent() instanceof ViewGroup parent
                && path.length() < MAX_PATH_LENGTH) {
            path.append(child.getClass().getSimpleName()).append(parent.indexOfChild(child))
                    .append('/');
            child = parent;
        }
        final int[] position = new int[2];
        view.getLocationInWindow(position);
        return new Mark("", page, dialog, getName(view), view.getClass().getName(),
                path.toString(), getShape(view, dialog), Math.round(view.getWidth() / mDensity),
                Math.round(view.getHeight() / mDensity),
                toPermille(position[0] + view.getWidth() / 2, mRoot.getWidth()),
                toPermille(position[1] + view.getHeight() / 2, mRoot.getHeight()));
    }

    /** 按钮所在弹窗的结构。不包含每次可能不同的内容：文字，没有名字的图片和文字，列表和网页里面。 */
    private String getShape(View view, boolean dialog) {
        View container = mRoot;
        if (!dialog) {
            // 向上找到最大的一块，但不能是整个页面。
            container = view.getParent() instanceof View parent ? parent : view;
            for (int i = 0; i < MAX_PARENTS && container.getParent() instanceof View parent
                    && (long) parent.getWidth() * parent.getHeight() * 10 < (long) mArea * 9; i++) {
                container = parent;
            }
        }
        final StringBuilder shape = new StringBuilder();
        addShape(container, 0, shape, new int[] {MAX_SHAPE_VIEWS});
        return Integer.toHexString(shape.toString().hashCode());
    }

    private static void addShape(View view, int depth, StringBuilder shape, int[] left) {
        final String name = getName(view);
        final boolean group = view instanceof ViewGroup;
        if (view.getVisibility() != View.VISIBLE
                || (!group && name.isEmpty() && !(view instanceof EditText)) || left[0]-- <= 0) {
            return;
        }
        shape.append(depth).append(view.getClass().getName()).append(name).append('/');
        if (group && !isScrollable(view) && !(view instanceof WebView)) {
            for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
                addShape(((ViewGroup) view).getChildAt(i), depth + 1, shape, left);
            }
        }
    }

    private static int toPermille(int value, int total) {
        return total == 0 ? 0 : value * 1000 / total;
    }

    /** 按绘制顺序查看所有没有隐藏的控件，网页不进去。 */
    private void forEach(Consumer<View> action) {
        final int[] left = {MAX_VIEWS};
        visit(mRoot, action, left);
    }

    private static void visit(View view, Consumer<View> action, int[] left) {
        if (view == null || view.getVisibility() != View.VISIBLE || left[0]-- <= 0) {
            return;
        }
        action.accept(view);
        if (view instanceof ViewGroup group && !(view instanceof WebView)) {
            for (int i = 0; i < group.getChildCount(); i++) {
                visit(group.getChildAt(i), action, left);
            }
        }
    }

    @Nullable
    private static CharSequence getText(View view) {
        return view instanceof TextView text ? text.getText() : null;
    }

    /** 资源里的名字，没有时为空串。 */
    @NonNull
    static String getName(View view) {
        final int id = view.getId();
        // 小于这个值的是运行时生成的编号，没有名字。
        if (id == View.NO_ID || (id >>> 24) == 0) {
            return "";
        }
        try {
            final String name = view.getResources().getResourceEntryName(id);
            return name.equals(OBFUSCATED_NAME) ? "" : name;
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static boolean isCloseName(View view) {
        final String name = getName(view).toLowerCase(Locale.ROOT);
        if ((name.contains("close") && !name.contains("disclose") && !name.contains("enclose"))
                || name.contains("dismiss")) {
            return true;
        }
        final CharSequence description = view.getContentDescription();
        return isCloseText(getText(view)) || isCloseText(description);
    }

    private static boolean isCloseText(@Nullable CharSequence text) {
        if (text == null || text.length() > 8) {
            return false;
        }
        return switch (text.toString().trim().toLowerCase(Locale.ROOT)) {
            case "关闭", "关闭广告", "close", "×", "✕", "✖", "╳" -> true;
            default -> false;
        };
    }

    static boolean isVisible(View view) {
        return view.isAttachedToWindow() && view.getWindowVisibility() == View.VISIBLE
                && view.isShown() && view.getAlpha() > 0.1f && getBounds(view) != null;
    }

    /** 在屏幕上露出的部分，完全看不见时为 null。 */
    @Nullable
    private static Rect getBounds(View view) {
        final Rect visible = new Rect();
        if (!view.getGlobalVisibleRect(visible) || visible.isEmpty()) {
            return null;
        }
        final int[] window = new int[2];
        final int[] screen = new int[2];
        view.getLocationInWindow(window);
        view.getLocationOnScreen(screen);
        visible.offset(screen[0] - window[0], screen[1] - window[1]);
        return visible;
    }

    /** 按钮中间是不是被后画的内容盖住了，这时点到的是别的东西。 */
    boolean isCovered(View button) {
        final Rect bounds = getWindowBounds(button);
        final int x = bounds.centerX();
        final int y = bounds.centerY();
        final boolean[] state = new boolean[2]; // 已经画过按钮、被盖住
        forEach(view -> {
            if (view == button) {
                state[0] = true;
            } else if (state[0] && !state[1] && getWindowBounds(view).contains(x, y)
                    && !isInside(view, button)) {
                final Drawable background = view.getBackground();
                state[1] = isClickable(view) || view instanceof WebView
                        || (background != null && background.getOpacity() == PixelFormat.OPAQUE);
            }
        });
        return state[1];
    }

    private static boolean isInside(View view, View parent) {
        for (View current = view; current != null;
                current = current.getParent() instanceof View next ? next : null) {
            if (current == parent) {
                return true;
            }
        }
        return false;
    }

    private static Rect getWindowBounds(View view) {
        final int[] position = new int[2];
        view.getLocationInWindow(position);
        return new Rect(position[0], position[1], position[0] + view.getWidth(),
                position[1] + view.getHeight());
    }

    private boolean isSmall(View view) {
        return view.getWidth() <= MAX_CLOSE_SIZE_DP * mDensity
                && view.getHeight() <= MAX_CLOSE_SIZE_DP * mDensity;
    }

    static boolean isClickable(View view) {
        return view.isEnabled() && (view.hasOnClickListeners() || view.isClickable());
    }

    /** 它自己或外面几层里能点的，太大的一层是广告本身，不算。 */
    @Nullable
    private View getClickable(View view) {
        View current = view;
        for (int i = 0; i <= MAX_PARENTS && current != null; i++) {
            if ((long) current.getWidth() * current.getHeight() * 8 > mArea) {
                return null;
            }
            if (isClickable(current)) {
                return current;
            }
            current = current.getParent() instanceof View parent ? parent : null;
        }
        return null;
    }

    /** 在可以滚动的列表里，说明是信息流广告，点了还要选原因，不处理。 */
    private static boolean isInList(View view) {
        for (ViewParent parent = view.getParent(); parent instanceof ViewGroup group;
                parent = parent.getParent()) {
            if (isScrollable(group)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isScrollable(View view) {
        final String name = view.getClass().getName();
        return view.isScrollContainer() || view instanceof ScrollView
                || view instanceof HorizontalScrollView || view instanceof AbsListView
                || name.endsWith("ScrollView") || name.endsWith("RecyclerView");
    }

    @Nullable
    private static View getCommonParent(View first, View second) {
        for (View parent = first; parent != null;
                parent = parent.getParent() instanceof View next ? next : null) {
            for (View other = second; other != null;
                    other = other.getParent() instanceof View next ? next : null) {
                if (other == parent) {
                    return parent;
                }
            }
        }
        return null;
    }

    /** 能说明是广告的：广告平台的控件，或者“广告”两个字。 */
    private static boolean isAdMark(View view) {
        final CharSequence text = getText(view);
        return isAdView(view) || (text != null && "广告".contentEquals(text));
    }

    private static boolean isAdView(View view) {
        return sAdClasses.computeIfAbsent(view.getClass(), type -> isAdClass(type.getName()));
    }

    static boolean isAdClass(String name) {
        for (String prefix : AD_CLASSES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReward(String page) {
        for (String prefix : REWARD_CLASSES) {
            if (page.startsWith(prefix)) {
                return true;
            }
        }
        return page.toLowerCase(Locale.ROOT).contains("reward");
    }
}
