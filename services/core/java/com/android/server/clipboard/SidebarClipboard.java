/* SPDX-License-Identifier: Apache-2.0 */
package com.android.server.clipboard;

import android.app.BlankPassApp;
import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;

import com.android.server.appop.BlankPassController;

/** Opt-in, local plain text only. Never resolve a URI or forward the original clip. */
final class SidebarClipboard {
    private static final String PACKAGE = "org.f19t.transfer";

    private SidebarClipboard() {}

    static void offer(Context context, Handler worker, int uid, ClipData clip) {
        if (clip.getItemCount() != 1 || !UserHandle.isApp(uid)) return;
        final long identity = Binder.clearCallingIdentity();
        try {
            final int user = UserHandle.getUserId(uid);
            if (!enabled(context, user)
                    || BlankPassController.isBlank(uid, BlankPassApp.ITEM_CLIPBOARD)) return;
            ClipDescription description = clip.getDescription();
            PersistableBundle extras = description.getExtras();
            if (extras != null && (extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)
                    || extras.getBoolean(ClipDescription.EXTRA_IS_REMOTE_DEVICE))) return;
            ClipData.Item item = clip.getItemAt(0);
            CharSequence raw = item.getText();
            if (!description.hasMimeType("text/plain") || raw == null || raw.length() > 4096
                    || item.getHtmlText() != null || item.getUri() != null
                    || item.getIntent() != null) return;
            final String text = raw.toString();
            final long when = SystemClock.elapsedRealtime();
            worker.post(() -> {
                try {
                    if (!enabled(context, user) || !HistoryFilter.accepts(text)) return;
                    // A partial install must not deliver private text to a lookalike user APK.
                    context.getPackageManager().getApplicationInfoAsUser(
                            PACKAGE, PackageManager.MATCH_SYSTEM_ONLY, user);
                    context.sendBroadcastAsUser(new Intent("org.f19t.transfer.COPY")
                            .setClassName(PACKAGE, PACKAGE + ".LocalReceiver")
                            .putExtra("text", text).putExtra("elapsed", when),
                            UserHandle.of(user));
                } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                    // Losing a history entry must not disrupt clipboard or disclose its text.
                }
            });
        } catch (RuntimeException ignored) {
            // Service and user state can change during a write.
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private static boolean enabled(Context context, int user) {
        if (Settings.Secure.getIntForUser(context.getContentResolver(),
                "ext_sidebar_history", 0, user) != 1) return false;
        Context local = context.createContextAsUser(UserHandle.of(user), 0);
        return Settings.Secure.getIntForUser(context.getContentResolver(),
                    "ext_sidebar_transfer", 0, user) == 1
                && Settings.Secure.getIntForUser(context.getContentResolver(),
                    "ext_sidebar", 0, user) == 1
                && Settings.Secure.getIntForUser(context.getContentResolver(),
                    "ext_features_enabled", 1, user) != 0
                && !local.getSystemService(UserManager.class).isProfile()
                && local.getSystemService(UserManager.class).isUserUnlocked()
                && !local.getSystemService(KeyguardManager.class).isDeviceLocked();
    }
}
