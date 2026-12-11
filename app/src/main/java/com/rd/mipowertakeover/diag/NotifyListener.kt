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
        DiagStore.get(this).append(
            DiagEvent(
                time = sbn.postTime,
                type = EventType.NOTIFY,
                pkg = sbn.packageName,
                msg = lat?.let { "延遲 ${Parsers.duration(it.first)}（依${it.second}）" } ?: "送達（App 未提供送出時間，無法計算延遲）",
                value = lat?.first,
            )
        )
    }

    companion object {
        fun component(context: Context) = ComponentName(context, NotifyListener::class.java)

        fun isEnabled(context: Context) =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
    }
}
