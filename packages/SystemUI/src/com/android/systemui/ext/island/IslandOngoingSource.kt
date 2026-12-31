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

package com.android.systemui.ext.island

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.text.format.DateUtils
import android.util.Log
import android.util.LruCache
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import com.android.systemui.statusbar.chips.call.domain.interactor.CallChipInteractor
import com.android.systemui.statusbar.chips.casttootherdevice.domain.interactor.MediaRouterChipInteractor
import com.android.systemui.statusbar.chips.casttootherdevice.domain.model.MediaRouterCastModel
import com.android.systemui.statusbar.chips.mediaprojection.domain.interactor.MediaProjectionChipInteractor
import com.android.systemui.statusbar.chips.mediaprojection.domain.model.ProjectionChipModel
import com.android.systemui.statusbar.chips.notification.domain.interactor.StatusBarNotificationChipsInteractor
import com.android.systemui.statusbar.chips.notification.domain.model.NotificationChipModel
import com.android.systemui.statusbar.chips.notification.ui.viewmodel.NotifChipsViewModel
import com.android.systemui.statusbar.chips.screenrecord.domain.interactor.ScreenRecordChipInteractor
import com.android.systemui.statusbar.chips.screenrecord.ui.viewmodel.ScreenRecordChipViewModel
import com.android.systemui.statusbar.chips.ui.model.Chronometer
import com.android.systemui.statusbar.chips.ui.model.OngoingActivityChipModel
import com.android.systemui.statusbar.notification.collection.notifcollection.CommonNotifCollection
import com.android.systemui.statusbar.notification.promoted.shared.model.PromotedNotificationContentModel
import com.android.systemui.statusbar.phone.ongoingcall.shared.model.OngoingCallModel
import com.android.systemui.util.time.SystemClock
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 通话、录屏、投屏和应用的实时活动。
 *
 * 数据全部来自系统自带的状态栏胶囊，这里只补上卡片需要的标题和按钮，不自己监听通知。
 */
@SysUISingleton
class IslandOngoingSource
@Inject
constructor(
    @Application private val context: Context,
    @Main private val mainDispatcher: CoroutineDispatcher,
    @Background private val backgroundDispatcher: CoroutineDispatcher,
    private val activityStarter: ActivityStarter,
    private val notifCollection: CommonNotifCollection,
    private val systemClock: SystemClock,
    private val callInteractor: CallChipInteractor,
    private val screenRecordViewModel: ScreenRecordChipViewModel,
    private val screenRecordInteractor: ScreenRecordChipInteractor,
    private val projectionInteractor: MediaProjectionChipInteractor,
    private val mediaRouterInteractor: MediaRouterChipInteractor,
    private val notificationChipsInteractor: StatusBarNotificationChipsInteractor,
    private val notificationChipsViewModel: NotifChipsViewModel,
) {
    private val appIcons = LruCache<String, Drawable>(APP_ICON_CACHE)

    val calls: Flow<List<IslandItem>> =
        callInteractor.ongoingCallState.map { state ->
            if (state is OngoingCallModel.InCall && !state.isAppVisible) {
                listOf(callItem(state))
            } else {
                emptyList()
            }
        }

    /** 录屏和投屏。录屏同时会占用投屏接口，所以正在录屏时不再显示“正在共享屏幕”。 */
    val projections: Flow<List<IslandItem>> =
        combine(
            screenRecordViewModel.chip,
            projectionInteractor.projection,
            mediaRouterInteractor.mediaRouterCastingState,
        ) { record, projection, routerCast ->
            val recording = record as? OngoingActivityChipModel.Active
            when {
                recording != null -> listOf(recordItem(recording))
                projection is ProjectionChipModel.Projecting -> listOf(projectionItem(projection))
                routerCast is MediaRouterCastModel.Casting ->
                    listOf(castItem(routerCast.deviceName) { mediaRouterInteractor.stopCasting() })
                else -> emptyList()
            }
        }

    /** 应用发布的实时活动，例如导航、打车、计时。数量做了限制，避免个别应用刷屏。 */
    val liveUpdates: Flow<List<IslandItem>> =
        combine(
                notificationChipsInteractor.allNotificationChips,
                notificationChipsViewModel.chips,
            ) { models, chips ->
                models to chips
            }
            .map { (models, chips) ->
                val contents = chips.associate { it.notificationKey to it.content }
                val eligible = models.filter { !it.isAppVisible && !it.isScreenShareNotification }
                val (extModels, otherModels) =
                    eligible.partition { it.packageName == EXT_ISLAND_PKG }
                val extEntries =
                    extModels
                        .map { model ->
                            val sbn = entrySbn(model.key)
                            val priority =
                                sbn?.notification?.extras?.getInt(EXTRA_EXT_PRIORITY, 0) ?: 0
                            Triple(model, sbn, priority)
                        }
                        .sortedWith(
                            compareByDescending<Triple<NotificationChipModel, android.service.notification.StatusBarNotification?, Int>> {
                                    it.third
                                }
                                .thenByDescending { it.second?.postTime ?: 0L }
                        )
                        .take(MAX_EXT_ISLAND_CARDS)
                val otherEntries =
                    otherModels
                        .groupBy { it.packageName }
                        .flatMap { it.value.take(MAX_CARDS_PER_APP) }
                        .map { model -> Triple(model, entrySbn(model.key), 0) }
                withContext(backgroundDispatcher) {
                    (extEntries + otherEntries).map { (model, sbn, _) ->
                        liveItem(model, sbn, contents[model.key])
                    }
                }
            }

    private suspend fun callItem(call: OngoingCallModel.InCall): IslandItem {
        val sbn = entrySbn(call.notificationKey)
        val extras = sbn?.notification?.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val hangUp =
            extras?.getParcelable(Notification.EXTRA_HANG_UP_INTENT, PendingIntent::class.java)
        return IslandItem(
            key = "call:${call.notificationKey}",
            kind = IslandKind.Call,
            icon = IslandIcon.Symbol(R.drawable.ic_ext_phone),
            trailing =
                // 还没有接通时没有开始时间
                if (call.startTimeMs > 0L) {
                    IslandText.Clock(
                        call.startTimeMs - systemClock.currentTimeMillis() +
                            systemClock.elapsedRealtime(),
                        countDown = false,
                    )
                } else {
                    null
                },
            title = title?.ifBlank { null } ?: call.appName,
            subtitle = context.getString(R.string.ext_island_ongoing_call),
            actions =
                listOfNotNull(
                    hangUp?.let {
                        IslandAction(
                            context.getString(R.string.ext_island_hang_up),
                            IslandAction.Style.Reject,
                        ) {
                            send(it)
                        }
                    }
                ),
            onOpen = call.intent?.let { intent -> { open(intent) } },
            onOpenFreeform = call.intent?.let { intent ->
                { com.android.wm.shell.ext.freeform.ExtFreeformBridge.openPendingIntentInFreeform(intent) }
            },
        )
    }

    private fun recordItem(chip: OngoingActivityChipModel.Active): IslandItem {
        val counting = chip.content is OngoingActivityChipModel.Content.Countdown
        return IslandItem(
            key = "record",
            kind = IslandKind.Record,
            icon = IslandIcon.Symbol(R.drawable.ic_ext_record),
            trailing = chip.content.toIslandText(),
            title = context.getString(R.string.ext_island_recording),
            actions =
                if (counting) emptyList()
                else listOf(stopAction { screenRecordInteractor.stopRecording() }),
        )
    }

    private fun projectionItem(projection: ProjectionChipModel.Projecting): IslandItem =
        if (projection.receiver == ProjectionChipModel.Receiver.CastToOtherDevice) {
            castItem(null) { projectionInteractor.stopProjecting() }
        } else {
            IslandItem(
                key = "share",
                kind = IslandKind.Cast,
                icon = IslandIcon.Symbol(R.drawable.ic_ext_devices),
                title =
                    context.getString(
                        if (projection.contentType == ProjectionChipModel.ContentType.Audio) {
                            R.string.ext_island_sharing_audio
                        } else {
                            R.string.ext_island_sharing
                        }
                    ),
                subtitle = appLabel(projection.projectionState.hostPackage),
                actions = listOf(stopAction { projectionInteractor.stopProjecting() }),
            )
        }

    private fun castItem(deviceName: String?, stop: () -> Unit) =
        IslandItem(
            key = "cast",
            kind = IslandKind.Cast,
            icon = IslandIcon.Symbol(R.drawable.ic_ext_devices),
            title =
                if (deviceName.isNullOrBlank()) context.getString(R.string.ext_island_casting)
                else context.getString(R.string.ext_island_casting_to, deviceName),
            actions = listOf(stopAction(stop)),
        )

    private fun liveItem(
        model: NotificationChipModel,
        sbn: android.service.notification.StatusBarNotification?,
        chipContent: OngoingActivityChipModel.Content?,
    ): IslandItem {
        // 只在解锁后显示，可以用完整内容
        val content = model.promotedContent.privateVersion
        val notification = sbn?.notification
        val trailing = chipContent?.toIslandText() ?: shortTextOf(content, notification)
        val extCategory =
            if (model.packageName == EXT_ISLAND_PKG) {
                notification?.extras?.getString(EXTRA_EXT_CATEGORY)
            } else {
                null
            }
        val acceptActionIndex =
            if (model.packageName == EXT_ISLAND_PKG) {
                notification?.extras?.getInt(EXTRA_EXT_ACCEPT_ACTION_INDEX, -1) ?: -1
            } else {
                -1
            }
        val extStyle = extCategory?.let(::extStyleOf)
        return IslandItem(
            key = "live:${model.key}",
            kind = IslandKind.Live,
            icon =
                extStyle?.first?.let { IslandIcon.Symbol(it) }
                    ?: appIcon(model.packageName, sbn?.userId ?: UserHandle.USER_CURRENT)?.let {
                        IslandIcon.App(it)
                    }
                    ?: IslandIcon.Symbol(R.drawable.ic_ext_message),
            trailing = trailing,
            title = content.title?.toString()?.ifBlank { null } ?: model.appName,
            subtitle = content.text?.toString(),
            progress = progressOf(content),
            progressSegments =
                content.newProgress
                    ?.takeIf { !it.isIndeterminate && it.segments.size > 1 }
                    ?.segments
                    ?.map { it.length } ?: emptyList(),
            actions = notification?.let { actionsOf(it, acceptActionIndex) } ?: emptyList(),
            onOpen = notification?.contentIntent?.let { intent -> { open(intent) } },
            onOpenFreeform = notification?.contentIntent?.let { intent ->
                { com.android.wm.shell.ext.freeform.ExtFreeformBridge.openPendingIntentInFreeform(intent) }
            },
            tintOverride = extStyle?.second,
            badgeOverride = extStyle?.third,
        )
    }

    private fun extStyleOf(category: String) =
        when (category) {
            "pickup_food" ->
                Triple(R.drawable.ic_ext_bag, IslandColors.Orange, IslandColors.BadgeOrange)
            "pickup_parcel" ->
                Triple(R.drawable.ic_ext_box, IslandColors.Green, IslandColors.BadgeTeal)
            "delivery", "ride", "transit" ->
                Triple(R.drawable.ic_ext_car, IslandColors.Blue, IslandColors.BadgeBlue)
            "loading" ->
                Triple(R.drawable.ic_ext_timer, IslandColors.Blue, IslandColors.BadgeGray)
            "hint" -> Triple(R.drawable.ic_ext_bell, IslandColors.Text, IslandColors.BadgeGray)
            "setup" -> Triple(R.drawable.ic_ext_gear, IslandColors.Blue, IslandColors.BadgeGray)
            else ->
                Triple(R.drawable.ic_ext_timer, IslandColors.Text, IslandColors.BadgeGray)
        }

    /**
     * 直接从通知里取胶囊的短文字。
     *
     * 系统每个应用只生成一个胶囊，同一个应用的第二个活动没有现成的内容可用。
     */
    private fun shortTextOf(
        content: PromotedNotificationContentModel,
        notification: Notification?,
    ): IslandText? {
        val short = content.shortCriticalText ?: notification?.shortCriticalText
        if (!short.isNullOrBlank()) return IslandText.Plain(short)
        return when (val time = content.time) {
            is PromotedNotificationContentModel.When.Chronometer ->
                IslandText.Clock(time.elapsedRealtimeMillis, time.isCountDown)
            is PromotedNotificationContentModel.When.Time ->
                // 与系统一致：接近现在或已经过去的时间，多半只是发通知的时刻
                if (time.currentTimeMillis >= systemClock.currentTimeMillis() + FUTURE_TIME_MS) {
                    IslandText.Until(time.currentTimeMillis)
                } else {
                    null
                }
            null -> null
        }
    }

    private fun progressOf(content: PromotedNotificationContentModel): Float? {
        content.newProgress?.let {
            return if (it.isIndeterminate || it.progressMax <= 0) null
            else (it.progress.toFloat() / it.progressMax).coerceIn(0f, 1f)
        }
        content.oldProgress?.let {
            return if (it.isIndeterminate || it.max <= 0) null
            else (it.progress.toFloat() / it.max).coerceIn(0f, 1f)
        }
        return null
    }

    /** 要输入文字的按钮（例如回复）在岛上做不了，不显示。 */
    private fun actionsOf(notification: Notification, acceptIndex: Int = -1): List<IslandAction> =
        notification.actions
            .orEmpty()
            .filter { it.actionIntent != null && it.remoteInputs.isNullOrEmpty() }
            .filter { !it.title.isNullOrBlank() }
            .take(MAX_ACTIONS)
            .mapIndexed { index, action ->
                val style =
                    if (index == acceptIndex) IslandAction.Style.Accept
                    else IslandAction.Style.Normal
                IslandAction(action.title.toString(), style) { send(action.actionIntent) }
            }

    private fun stopAction(stop: () -> Unit) =
        IslandAction(context.getString(R.string.ext_island_stop), IslandAction.Style.Reject, stop)

    private suspend fun entrySbn(key: String) =
        withContext(mainDispatcher) { notifCollection.getEntry(key)?.sbn }

    private fun open(intent: PendingIntent) {
        activityStarter.postStartActivityDismissingKeyguard(intent)
    }

    private fun send(intent: PendingIntent) {
        if (intent.isActivity) {
            open(intent)
            return
        }
        try {
            // 与点通知里的按钮一致：用户主动点的，允许应用随后打开界面
            val options =
                ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
            intent.send(options.toBundle())
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "按钮对应的操作已失效", e)
        }
    }

    private fun appIcon(packageName: String, userId: Int): Drawable? {
        val cacheKey = "$userId:$packageName"
        appIcons.get(cacheKey)?.let {
            return it
        }
        return try {
            val pm = context.packageManager
            val info =
                pm.getApplicationInfoAsUser(
                    packageName,
                    PackageManager.ApplicationInfoFlags.of(0),
                    if (userId >= 0) userId else ActivityManager.getCurrentUser(),
                )
            pm.getApplicationIcon(info).also { appIcons.put(cacheKey, it) }
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun appLabel(packageName: String?): String? {
        if (packageName == null) return null
        return try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    private companion object {
        const val TAG = "ExtIsland"
        const val MAX_ACTIONS = 3
        const val APP_ICON_CACHE = 8
        /** 与 NotifChipsViewModel 的 FUTURE_TIME_THRESHOLD_MILLIS 一致。 */
        const val FUTURE_TIME_MS = 60_000L
        const val EXT_ISLAND_PKG = "org.f19t.island"
        const val EXTRA_EXT_CATEGORY = "org.f19t.island.CATEGORY"
        const val EXTRA_EXT_PRIORITY = "org.f19t.island.PRIORITY"
        const val EXTRA_EXT_ACCEPT_ACTION_INDEX = "org.f19t.island.ACCEPT_ACTION_INDEX"
        const val MAX_EXT_ISLAND_CARDS = 6
        const val MAX_CARDS_PER_APP = 3
    }
}

/** 把系统胶囊的内容换成岛的文字。放不下的长文字交给界面截断。 */
internal fun OngoingActivityChipModel.Content.toIslandText(): IslandText? =
    when (this) {
        is OngoingActivityChipModel.Content.Text -> IslandText.Plain(text)
        is OngoingActivityChipModel.Content.TextVariants ->
            // 从最短的里选，胶囊的位置很小
            textVariants.minByOrNull { it.length }?.let { IslandText.Plain(it) }
        is OngoingActivityChipModel.Content.Timer ->
            when (val chronometer = value) {
                is Chronometer.Running ->
                    IslandText.Clock(
                        chronometer.eventTime.asElapsedRealtime(timeSource),
                        chronometer.isCountdown,
                    )
                is Chronometer.Paused ->
                    IslandText.Plain(
                        DateUtils.formatElapsedTime(
                            chronometer.atDuration.seconds.coerceAtLeast(0L)
                        )
                    )
            }
        is OngoingActivityChipModel.Content.ShortTimeDelta -> IslandText.Until(time)
        is OngoingActivityChipModel.Content.Countdown ->
            IslandText.Plain(secondsUntilStarted.toString())
        is OngoingActivityChipModel.Content.IconOnly -> null
    }
