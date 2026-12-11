package com.rd.mipowertakeover.diag

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process

/** 用「使用情況存取權」查 App 的前景紀錄；權限可用 Shizuku 授予 */
object Foreground {

    fun granted(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
        ) == AppOpsManager.MODE_ALLOWED
    }

    /**
     * 通知出現時 [pkg] 是否在前景或剛被開啟。
     * @return 沒有權限時回傳 null
     */
    fun openedAt(context: Context, pkg: String, postTime: Long): Boolean? {
        if (!granted(context)) return null
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val list = mutableListOf<Pair<Long, Int>>()
        runCatching {
            val events = usm.queryEvents(postTime - 30 * 60_000L, postTime + 1_000)
            val e = UsageEvents.Event()
            while (events.getNextEvent(e)) {
                if (e.packageName == pkg) list += e.timeStamp to e.eventType
            }
        }.onFailure { return null }
        return Parsers.openedAt(list, postTime)
    }
}
