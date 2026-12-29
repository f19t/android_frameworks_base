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

package com.android.systemui.screenshot

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.UserHandle
import android.provider.Settings
import androidx.appcompat.content.res.AppCompatResources
import com.android.systemui.res.R
import com.android.systemui.screenshot.ui.viewmodel.ActionButtonAppearance

/**
 * 万能上岛 V2：在 SystemUI 截图预览操作栏中提供「上岛」按钮。
 *
 * 仅当 `ext_features_enabled != 0 && ext_ai_island == 1` 且已安装 `org.f19t.island` 时显示；
 * 关闭开关后与原版完全一致。
 */
internal object ExtScreenshotIslandAction {
    private const val KEY_MASTER = "ext_features_enabled"
    private const val KEY_AI_ISLAND = "ext_ai_island"
    private const val ISLAND_PACKAGE = "org.f19t.island"
    private const val EXTRA_SOURCE_LABEL = "org.f19t.island.extra.SOURCE_LABEL"

    fun maybeAddButton(
        context: Context,
        packageManager: PackageManager,
        actionsCallback: ScreenshotActionsController.ActionsCallback,
        onDeferrableActionTapped: (suspend (ScreenshotSavedResult) -> Unit) -> Unit,
        actionExecutor: ActionExecutor,
    ) {
        if (!isEnabled(context)) return
        val probe =
            Intent(Intent.ACTION_SEND)
                .setType("image/*")
                .setPackage(ISLAND_PACKAGE)
        if (packageManager.resolveActivity(probe, 0) == null) return

        val label = context.resources.getString(R.string.ext_screenshot_island_label)
        val desc = context.resources.getString(R.string.ext_screenshot_island_description)
        actionsCallback.provideActionButton(
            ActionButtonAppearance(
                AppCompatResources.getDrawable(context, R.drawable.ic_ext_screenshot_island),
                label,
                desc,
            ),
            showDuringEntrance = true,
        ) {
            onDeferrableActionTapped { result ->
                val intent =
                    Intent(Intent.ACTION_SEND)
                        .setType("image/*")
                        .setPackage(ISLAND_PACKAGE)
                        .putExtra(Intent.EXTRA_STREAM, result.uri)
                        .putExtra(EXTRA_SOURCE_LABEL, label)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                actionExecutor.startSharedTransition(intent, result.user, false)
            }
        }
    }

    private fun isEnabled(context: Context): Boolean {
        val resolver = context.contentResolver
        val master =
            Settings.Secure.getIntForUser(
                resolver,
                KEY_MASTER,
                1,
                UserHandle.USER_CURRENT,
            ) != 0
        return master &&
            Settings.Secure.getIntForUser(
                resolver,
                KEY_AI_ISLAND,
                0,
                UserHandle.USER_CURRENT,
            ) == 1
    }
}
