/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.SharedPreferences
import android.service.notification.StatusBarNotification
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.notification.collection.NotifPipeline
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.PipelineEntry
import com.android.systemui.statusbar.notification.collection.listbuilder.pluggable.NotifSectioner
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import com.android.systemui.statusbar.notification.collection.render.NodeController
import com.android.systemui.statusbar.notification.stack.BUCKET_ALERTING
import com.android.systemui.statusbar.notification.stack.BUCKET_FOREGROUND_SERVICE

/** Main-thread pipeline state. Pins expire with the entry. Only channel choices survive a restart. */
object ShadeOrganizer {
    private var preferences: SharedPreferences? = null
    private var pipeline: NotifPipeline? = null
    private var status: StatusBarStateController? = null
    private val pinned = mutableSetOf<String>()
    var header: NodeController? = null

    val pins: NotifSectioner = object : NotifSectioner("UserPinned", BUCKET_FOREGROUND_SERVICE) {
        override fun isInSection(entry: PipelineEntry) =
            entry is NotificationEntry && isPinned(entry.key) && canPin(entry) &&
                status?.state == StatusBarState.SHADE
    }

    val other: NotifSectioner = object : NotifSectioner("Other", BUCKET_ALERTING) {
        override fun isInSection(entry: PipelineEntry) = isOther(entry)
        override fun getHeaderNodeController() = header
    }

    @JvmStatic
    fun attach(list: NotifPipeline, state: StatusBarStateController) {
        pipeline = list
        status = state
        list.addCollectionListener(object : NotifCollectionListener {
            override fun onRankingApplied() {
                // A channel can become silent or a pinned item can be regrouped on update.
                // Do not keep an invisible pin that prevents a later clear.
                if (pinned.isNotEmpty()) pinned.removeAll { key ->
                    val item = list.getEntry(key)
                    item == null || !canPin(item)
                }
            }

            override fun onEntryRemoved(entry: NotificationEntry, reason: Int) {
                pinned.remove(entry.key)
            }
        })
        list.addPreGroupFilter(ShadeClear.filter)
    }

    fun load(prefs: SharedPreferences) {
        preferences = prefs
        other.invalidateList("Channel choices loaded")
    }

    fun entry(key: String) = pipeline?.getEntry(key)
    fun all() = pipeline?.getAllNotifs() ?: emptyList()
    @JvmStatic fun isPinned(key: String) = key in pinned

    fun canPin(entry: NotificationEntry) = entry.channel != null && !entry.sbn.isGroup && !entry.isBundled &&
        !entry.isBubble && !entry.sbn.isOngoing && !entry.isCanceled &&
        entry.importance >= NotificationManager.IMPORTANCE_DEFAULT

    fun togglePin(entry: NotificationEntry) {
        if (!pinned.remove(entry.key) && canPin(entry)) pinned.add(entry.key)
        entry.row?.entryAdapter?.apply {
            markForUserTriggeredMovement(true)
            onImportanceChanged()
        }
        entry.row?.invalidate()
        pins.invalidateList("Pin changed")
    }

    private fun key(entry: NotificationEntry) =
        with(entry.sbn) { "${user.identifier}:$uid:$packageName:${entry.channel?.id}" }

    fun canMove(entry: NotificationEntry): Boolean {
        val n = entry.sbn.notification
        return preferences != null && canPin(entry) &&
            !isPinned(entry.key) && entry.importance == NotificationManager.IMPORTANCE_DEFAULT &&
            !entry.ranking.isConversation && !n.isStyle(Notification.MessagingStyle::class.java) &&
            n.fullScreenIntent == null && !n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
            n.extras.getInt(Notification.EXTRA_PROGRESS_MAX) <= 0 &&
            !n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE) &&
            entry.sbn.packageName != "org.f19t.island"
    }

    fun move(entry: NotificationEntry, toOther: Boolean) {
        if (!canMove(entry) || !matches(entry, true)) return
        preferences?.edit()?.putBoolean(key(entry), toOther)?.apply()
        val channelKey = key(entry)
        for (item in all()) {
            if (key(item) != channelKey) continue
            item.row?.entryAdapter?.apply {
                markForUserTriggeredMovement(true)
                onImportanceChanged()
            }
        }
        other.invalidateList("Channel moved")
    }

    @JvmStatic
    fun isOther(item: PipelineEntry): Boolean {
        val entry = item as? NotificationEntry ?: return false
        if (status?.state != StatusBarState.SHADE || !canMove(entry)) return false
        val prefs = preferences ?: return false
        val key = key(entry)
        val manual = if (prefs.contains(key)) prefs.getBoolean(key, false) else null
        return matches(entry, manual)
    }

    fun matches(entry: NotificationEntry, choice: Boolean?) =
        NotificationPolicy.other(entry.sbn.notification.category,
            entry.channel?.name?.toString().orEmpty(), choice) { preview(entry.sbn) }

    private fun preview(sbn: StatusBarNotification): String {
        val extras = sbn.notification.extras
        fun field(name: String) = extras.getCharSequence(name)?.take(180)?.toString().orEmpty()
        return field(Notification.EXTRA_TITLE) + " " + field(Notification.EXTRA_TEXT) +
            " " + field(Notification.EXTRA_BIG_TEXT)
    }
}
