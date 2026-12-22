package com.rd.mipowertakeover.diag

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import com.rd.mipowertakeover.Keeper
import com.rd.mipowertakeover.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本機排程通知測試：每隔 N 分鐘用「精確且可在 Doze 中觸發」的鬧鐘喚醒本 App、發一則通知，
 * 記錄「預定時間 → 實際觸發」的延遲。
 *
 * 它測的是「系統會不會準時喚醒被保活的 App」，不經過 Google 伺服器；
 * 真正的 FCM 推播延遲由 [NotifyListener] 監聽目標 App（例如 Notification Test、LINE）得到。
 */
object AlarmTest {

    private const val CHANNEL = "alarm_test"
    private const val NOTIFY_ID = 4201
    private const val EXTRA_AT = "at"
    val INTERVALS = listOf(10, 15, 30, 60)

    private fun sp(c: Context) = c.getSharedPreferences("alarm_test", Context.MODE_PRIVATE)

    fun isActive(c: Context) = sp(c).getBoolean("active", false)
    fun interval(c: Context) = sp(c).getInt("interval", 15)
    fun nextAt(c: Context) = sp(c).getLong("next_at", 0)

    fun canExact(c: Context) = c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun start(c: Context, minutes: Int) {
        sp(c).edit {
            putBoolean("active", true)
            putInt("interval", minutes)
            putInt("seq", 0)
        }
        DiagStore.get(c).append(
            DiagEvent(System.currentTimeMillis(), EventType.INFO, msg = "開始排程測試：每 $minutes 分鐘" +
                if (canExact(c)) "" else "（未取得精確鬧鐘權限，改用非精確鬧鐘，延遲會偏大）")
        )
        scheduleNext(c)
    }

    fun stop(c: Context) {
        sp(c).edit { putBoolean("active", false); putLong("next_at", 0) }
        c.getSystemService(AlarmManager::class.java).cancel(pending(c, 0))
        DiagStore.get(c).append(DiagEvent(System.currentTimeMillis(), EventType.INFO, msg = "停止排程測試"))
    }

    fun scheduleNext(c: Context) {
        if (!isActive(c)) return
        val at = System.currentTimeMillis() + interval(c) * 60_000L
        sp(c).edit { putLong("next_at", at) }
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = pending(c, at)
        if (canExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    private fun pending(c: Context, at: Long): PendingIntent = PendingIntent.getBroadcast(
        c, 0,
        Intent(c, AlarmTestReceiver::class.java).putExtra(EXTRA_AT, at),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    internal fun onFire(c: Context, scheduledAt: Long) {
        val now = System.currentTimeMillis()
        val delay = (now - scheduledAt).coerceAtLeast(0)
        val seq = sp(c).getInt("seq", 0) + 1
        sp(c).edit { putInt("seq", seq) }

        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(scheduledAt))
        val text = "#$seq 預定 $time，延遲 ${Parsers.duration(delay)}"
        DiagStore.get(c).append(DiagEvent(now, EventType.ALARM, msg = text, value = delay))
        notify(c, text)
        scheduleNext(c)
    }

    private fun notify(c: Context, text: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "排程測試", NotificationManager.IMPORTANCE_DEFAULT)
        )
        if (!NotificationManagerCompat.from(c).areNotificationsEnabled()) return
        val n = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("保活排程測試")
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(c).notify(NOTIFY_ID, n) }
    }
}

class AlarmTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!AlarmTest.isActive(context)) return
        AlarmTest.onFire(context, intent.getLongExtra("at", System.currentTimeMillis()))
    }
}

/** 重開機後鬧鐘會被清掉，重新排程；並記錄重開機事件 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        DiagStore.get(context).append(
            DiagEvent(System.currentTimeMillis(), EventType.INFO, msg = "手機重新開機")
        )
        AlarmTest.scheduleNext(context)
        Keeper.scheduleAfterBoot(context)
    }
}
