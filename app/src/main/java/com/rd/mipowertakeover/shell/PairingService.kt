package com.rd.mipowertakeover.shell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import com.rd.mipowertakeover.MainActivity
import com.rd.mipowertakeover.R
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 配對時的前景服務。
 * 系統的配對碼視窗一離開就會失效，所以讓使用者留在設定畫面，直接在通知裡輸入配對碼。
 */
class PairingService : Service() {

    enum class Status { IDLE, SEARCHING, FOUND, PAIRING, WRONG_CODE, DONE, TIMEOUT }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mdns: AdbMdns? = null
    private var host: String? = null
    private var port = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CODE -> {
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)
                    ?: intent.getStringExtra(KEY_CODE)
                pair(code?.filter(Char::isDigit)?.toString().orEmpty())
            }
            else -> search()
        }
        return START_NOT_STICKY
    }

    private fun search() {
        update(Status.SEARCHING)
        if (mdns != null) return
        mdns = AdbMdns(this, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { address, p ->
            scope.launch {
                if (address != null && p > 0) {
                    host = address.hostAddress
                    port = p
                    // 同一個服務可能回報多次，不要重複跳通知
                    if (_status.value == Status.SEARCHING) update(Status.FOUND)
                } else {
                    // 配對視窗關掉了
                    port = -1
                    if (_status.value == Status.FOUND) update(Status.SEARCHING)
                }
            }
        }.also { it.start() }
    }

    private fun pair(code: String) {
        val h = host
        if (h == null || port <= 0) return update(Status.SEARCHING)
        if (code.length != 6) return update(Status.WRONG_CODE)
        update(Status.PAIRING)
        scope.launch {
            if (AdbShell.pair(h, port, code) == null) finish(Status.DONE) else update(Status.WRONG_CODE)
        }
    }

    // shortService 最多執行約 3 分鐘
    override fun onTimeout(startId: Int) = finish(Status.TIMEOUT)

    private fun finish(s: Status) {
        _status.value = s
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).notify(RESULT_ID, build(s))
        stopSelf()
    }

    override fun onDestroy() {
        mdns?.stop()
        scope.cancel()
        if (_status.value !in setOf(Status.DONE, Status.TIMEOUT)) _status.value = Status.IDLE
        super.onDestroy()
    }

    private fun update(s: Status) {
        _status.value = s
        val n = build(s)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } else {
            startForeground(NOTIFY_ID, n)
        }
    }

    private fun build(s: Status): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "配對", NotificationManager.IMPORTANCE_HIGH)
        )
        val (title, text) = when (s) {
            Status.FOUND -> "請輸入 6 位數配對碼" to "展開這則通知，點「輸入配對碼」"
            Status.PAIRING -> "配對中…" to "請稍候"
            Status.WRONG_CODE -> "配對沒有成功" to "請確認配對碼視窗還開著，再輸入一次"
            Status.DONE -> "設定完成" to "點這裡回到 App"
            Status.TIMEOUT -> "等太久了" to "點這裡回到 App 重新開始"
            else -> "等待配對碼" to "請在「無線偵錯」裡點「使用配對碼配對裝置」"
        }
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setOnlyAlertOnce(s == Status.SEARCHING || s == Status.PAIRING)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            )
        if (s == Status.FOUND || s == Status.WRONG_CODE) {
            // 系統要把輸入內容寫進 Intent，所以必須是 MUTABLE；目標是明確指定的本服務
            val reply = PendingIntent.getService(
                this, 1, Intent(this, PairingService::class.java).setAction(ACTION_CODE),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
            )
            b.addAction(
                Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_shield), "輸入配對碼", reply)
                    .addRemoteInput(RemoteInput.Builder(KEY_CODE).setLabel("6 位數配對碼").build())
                    .build()
            )
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL = "pairing"
        private const val NOTIFY_ID = 200
        private const val RESULT_ID = 201
        private const val ACTION_CODE = "code"
        private const val KEY_CODE = "code"

        private val _status = MutableStateFlow(Status.IDLE)
        val status: StateFlow<Status> = _status.asStateFlow()

        fun start(c: Context) {
            c.getSystemService(NotificationManager::class.java).cancel(RESULT_ID)
            AdbShell.beginPairing()
            c.startForegroundService(Intent(c, PairingService::class.java))
        }

        /** 分割畫面時，也可以直接在 App 裡輸入 */
        fun submit(c: Context, code: String) {
            c.startService(Intent(c, PairingService::class.java).setAction(ACTION_CODE).putExtra(KEY_CODE, code))
        }
    }
}
