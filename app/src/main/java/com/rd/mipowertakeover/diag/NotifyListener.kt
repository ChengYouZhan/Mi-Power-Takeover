package com.rd.mipowertakeover.diag

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.rd.mipowertakeover.data.Prefs

/**
 * 監聽目標 App 的通知，記錄送達時間與延遲。
 * 只記錄時間和延遲，不保存通知標題或內容。
 */
class NotifyListener : NotificationListenerService() {

    /** 同一則通知更新時不重複記錄：key -> 訊息時間 */
    private val seen = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 300
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        if (sbn.packageName !in Prefs(this).allTargets()) return

        val n = sbn.notification
        if (n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_GROUP_SUMMARY) != 0) return

        val msgTime = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
                ?.messages?.lastOrNull()?.timestamp
        }.getOrNull()
        val stamp = msgTime ?: n.`when`
        synchronized(seen) {
            if (seen[sbn.key] == stamp) return
            seen[sbn.key] = stamp
        }

        val lat = Parsers.latency(sbn.postTime, n.`when`, msgTime)
        val opened = Foreground.openedAt(this, sbn.packageName, sbn.postTime)
        val how = when (opened) {
            true -> "App 開啟中才出現（不是背景推播）"
            false -> "背景送達"
            null -> null
        }
        val latText = when {
            lat != null -> "延遲 ${Parsers.duration(lat.first)}（依${lat.second}）"
            msgTime != null -> "App 的訊息時間就是通知當下（例如 LINE），無法計算延遲"
            else -> "App 未提供送出時間，無法計算延遲"
        }
        DiagStore.get(this).append(
            DiagEvent(
                time = sbn.postTime,
                type = EventType.NOTIFY,
                pkg = sbn.packageName,
                msg = listOfNotNull(how, latText).joinToString(" · "),
                value = lat?.first,
                data = opened?.let { org.json.JSONObject().put("opened", it) },
            )
        )
    }

    companion object {
        fun component(context: Context) = ComponentName(context, NotifyListener::class.java)

        fun isEnabled(context: Context) =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
    }
}
