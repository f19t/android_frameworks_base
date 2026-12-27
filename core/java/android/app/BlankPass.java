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

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.telephony.CarrierConfigManager;
import android.telephony.CellInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import com.android.internal.telephony.PhoneConstants;

import java.util.ArrayList;
import java.util.List;

/**
 * 空白通行证在应用进程里的部分，规则由系统服务里的 BlankPassController 管理。
 *
 * <p>“当作没有插卡”只能在应用自己的进程里做：运营商和国家不需要权限就能读，有的还直接来自系统属性，不经过
 * 任何服务。开关在进程启动时传入，之后不变；改动开关时系统会结束应用的进程。不在名单内的应用和系统进程里
 * {@link #isNoSim} 始终为 false，各处行为与原来一致。
 *
 * @hide
 */
public final class BlankPass {
    /** 随系统设置传入的键，只有名单内的应用能收到。 */
    public static final String KEY_NO_SIM = "ext_no_sim";

    private static volatile boolean sNoSim;

    private BlankPass() {}

    /**
     * 进程启动时调用一次，要早于应用的任何代码。
     *
     * @param config 随启动参数一起传来，读取它时还不知道开关，所以在这里补上清零
     */
    static void init(@Nullable Bundle coreSettings, @Nullable Configuration config) {
        if (coreSettings == null || !coreSettings.getBoolean(KEY_NO_SIM)) {
            return;
        }
        coreSettings.remove(KEY_NO_SIM);
        sNoSim = true;
        if (config != null) {
            filterConfiguration(config);
        }
    }

    /** 本进程是否当作没有插卡。 */
    public static boolean isNoSim() {
        return sNoSim;
    }

    /** 系统配置里的国家和运营商代码来自 SIM 卡，没有插卡时为 0。 */
    public static void filterConfiguration(@NonNull Configuration config) {
        if (sNoSim) {
            config.mcc = 0;
            config.mnc = 0;
        }
    }

    /**
     * 与 SIM 卡有关的系统属性在没有插卡时的值，TelephonyManager 里的运营商和国家都从这里来。
     *
     * @return 不需要替换时为 null
     */
    @Nullable
    public static String getSystemProperty(@Nullable String key, @Nullable String def) {
        if (!sNoSim || key == null) {
            return null;
        }
        if (key.equals("gsm.sim.state")) {
            return Intent.SIM_STATE_ABSENT;
        }
        if (key.startsWith("gsm.sim.operator.") || key.startsWith("gsm.operator.")) {
            return def == null ? "" : def;
        }
        return null;
    }

    /** 附近的基站也能看出国家和运营商。 */
    public static List<CellInfo> filterCellInfo(List<CellInfo> cellInfo) {
        return sNoSim ? new ArrayList<>() : cellInfo;
    }

    /** 这两个数据源不需要权限就能查到运营商，没有插卡时查询结果也是空的。 */
    static boolean isProviderHidden(@Nullable String authority) {
        return sNoSim && ("service-state".equals(authority) || "carrier_id".equals(authority));
    }

    /**
     * 有些系统广播不需要权限就能收到，里面有插卡状态、运营商和国家，注册时还会拿到旧的一份。换成没有插卡时
     * 的内容，只保留卡槽号。
     */
    static void filterBroadcast(@Nullable Intent intent) {
        if (!sNoSim || intent == null || intent.getAction() == null) {
            return;
        }
        final Bundle extras = new Bundle();
        switch (intent.getAction()) {
            case Intent.ACTION_SIM_STATE_CHANGED:
                extras.putString(PhoneConstants.PHONE_NAME_KEY, "Phone");
                extras.putString(Intent.EXTRA_SIM_STATE, Intent.SIM_STATE_ABSENT);
                break;
            case TelephonyManager.ACTION_SERVICE_PROVIDERS_UPDATED:
                extras.putBoolean(TelephonyManager.EXTRA_SHOW_SPN, false);
                extras.putBoolean(TelephonyManager.EXTRA_SHOW_PLMN, false);
                break;
            case TelephonyManager.ACTION_NETWORK_COUNTRY_CHANGED:
                extras.putString(TelephonyManager.EXTRA_NETWORK_COUNTRY, "");
                break;
            case TelephonyManager.ACTION_SUBSCRIPTION_CARRIER_IDENTITY_CHANGED:
                extras.putInt(TelephonyManager.EXTRA_CARRIER_ID,
                        TelephonyManager.UNKNOWN_CARRIER_ID);
                extras.putInt(TelephonyManager.EXTRA_SUBSCRIPTION_ID,
                        SubscriptionManager.INVALID_SUBSCRIPTION_ID);
                break;
            case TelephonyManager.ACTION_SUBSCRIPTION_SPECIFIC_CARRIER_IDENTITY_CHANGED:
                extras.putInt(TelephonyManager.EXTRA_SPECIFIC_CARRIER_ID,
                        TelephonyManager.UNKNOWN_CARRIER_ID);
                extras.putInt(TelephonyManager.EXTRA_SUBSCRIPTION_ID,
                        SubscriptionManager.INVALID_SUBSCRIPTION_ID);
                break;
            case CarrierConfigManager.ACTION_CARRIER_CONFIG_CHANGED:
            case SubscriptionManager.ACTION_DEFAULT_SUBSCRIPTION_CHANGED:
            case SubscriptionManager.ACTION_DEFAULT_SMS_SUBSCRIPTION_CHANGED:
            case TelephonyManager.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED:
            case TelephonyManager.ACTION_DEFAULT_VOICE_SUBSCRIPTION_CHANGED:
                break;
            default:
                return;
        }
        for (String key : new String[] {
                PhoneConstants.PHONE_KEY, SubscriptionManager.EXTRA_SLOT_INDEX}) {
            if (intent.hasExtra(key)) {
                extras.putInt(key, intent.getIntExtra(key, 0));
            }
        }
        intent.replaceExtras(extras);
    }

    /**
     * 电话服务拒绝时，判断是应用真的没有权限，还是权限在手、但被设成了“忽略”。前者照旧抛出异常；后者直接
     * 返回，由调用者给出空值，应用没有理由处理这种异常，抛出去会闪退。
     *
     * @param permissions 拥有其中一个就算有权限
     */
    public static void rethrowUnlessIgnored(@NonNull SecurityException e,
            @Nullable Context context, @NonNull String... permissions) {
        final Context self = context != null ? context : ActivityThread.currentApplication();
        if (self != null) {
            for (String permission : permissions) {
                if (self.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
                    return;
                }
            }
        }
        throw e;
    }
}
