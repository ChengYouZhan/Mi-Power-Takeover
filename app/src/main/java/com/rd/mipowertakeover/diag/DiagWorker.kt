package com.rd.mipowertakeover.diag

import android.content.Context
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.rd.mipowertakeover.shell.Shell
import java.util.concurrent.TimeUnit

/**
 * 背景定期擷取診斷資料（WorkManager 最短間隔 15 分鐘）。
 * 手機在 Doze 中時，系統只會在維護時段放行，實際間隔會拉長，這本身也是診斷資訊。
 */
class DiagWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val n = Collector.collect(applicationContext)
        if (n < 0) {
            DiagStore.get(applicationContext).append(
                DiagEvent(System.currentTimeMillis(), EventType.INFO, msg = "背景擷取略過：尚未連線")
            )
        }
        Shell.release()
        return Result.success()
    }
}

object Monitor {
    private const val WORK = "diag_periodic"

    private fun sp(c: Context) = c.getSharedPreferences("diag_monitor", Context.MODE_PRIVATE)

    fun isEnabled(c: Context) = sp(c).getBoolean("enabled", false)

    fun setEnabled(c: Context, on: Boolean) {
        sp(c).edit { putBoolean("enabled", on) }
        val wm = WorkManager.getInstance(c)
        if (on) {
            wm.enqueueUniquePeriodicWork(
                WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<DiagWorker>(15, TimeUnit.MINUTES).build(),
            )
        } else {
            wm.cancelUniqueWork(WORK)
        }
        DiagStore.get(c).append(
            DiagEvent(System.currentTimeMillis(), EventType.INFO, msg = if (on) "開啟背景定期記錄" else "關閉背景定期記錄")
        )
    }
}
