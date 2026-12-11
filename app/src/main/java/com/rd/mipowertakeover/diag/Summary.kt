package com.rd.mipowertakeover.diag

/** 一段時間內單一 App 的統計 */
data class AppSummary(
    val pkg: String,
    /** Greezer 累計凍結次數在期間內的增加量（依快照計算，最可靠） */
    val freezeCount: Long,
    /** History 中看到的凍結事件（History 只保留十幾分鐘，可能少算） */
    val freezeEvents: Int,
    val kills: Int,
    val died: Int,
    val pidChanges: Int,
    val notifies: Int,
    /** App 開啟中或剛開啟時才出現的通知（開啟後補發，代表背景時沒收到） */
    val openedNotifies: Int,
    /** 確定在背景送達的通知 */
    val backgroundNotifies: Int,
    /** FCM 收到給這個 App 的推播 */
    val pushes: Int,
    /** FCM 收到但送不進 App */
    val pushFailed: Int,
    /** 有算出延遲的通知 */
    val latencies: List<Long>,
    val latest: AppSnap?,
) {
    val avgLatency get() = if (latencies.isEmpty()) null else latencies.average().toLong()
    val maxLatency get() = latencies.maxOrNull()
    /** 延遲超過 1 分鐘的通知數 */
    val slowCount get() = latencies.count { it > 60_000 }
}

data class AlarmSummary(val count: Int, val avg: Long?, val max: Long?, val over1min: Int)

object Summary {

    fun apps(events: List<DiagEvent>, pkgs: List<String>): List<AppSummary> {
        val snaps = events.filter { it.type == EventType.SNAPSHOT }.sortedBy { it.time }
        fun snapOf(e: DiagEvent, pkg: String): AppSnap? =
            e.data?.optJSONObject("apps")?.optJSONObject(pkg)?.let(AppSnap::fromJson)

        return pkgs.map { pkg ->
            val mine = events.filter { it.pkg == pkg }
            val counts = snaps.mapNotNull { snapOf(it, pkg)?.gzCount }
            val notify = mine.filter { it.type == EventType.NOTIFY }
            // 舊版把「訊息時間＝通知當下」的 App（例如 LINE）算成幾毫秒延遲，這裡排除
            val lat = notify.mapNotNull { it.value }.filter { it >= Parsers.MIN_REAL_LATENCY_MS }
            val push = mine.filter { it.type == EventType.PUSH }
            AppSummary(
                pkg = pkg,
                freezeCount = counterDelta(counts),
                freezeEvents = mine.count { it.type == EventType.FREEZE },
                kills = mine.count { it.type == EventType.KILL },
                died = mine.count { it.type == EventType.DIED },
                pidChanges = mine.count { it.type == EventType.PID_CHANGE },
                notifies = notify.size,
                openedNotifies = notify.count { it.data?.optBoolean("opened") == true },
                backgroundNotifies = notify.count { it.data?.has("opened") == true && !it.data.optBoolean("opened") },
                pushes = push.size,
                pushFailed = push.count { it.data?.optString("result") in setOf("STOPPED", "FAILED") },
                latencies = lat,
                latest = snaps.lastOrNull()?.let { snapOf(it, pkg) },
            )
        }
    }

    /** 累計計數器的增加量；數字變小代表重開機或系統重置，從新值重新累加 */
    fun counterDelta(values: List<Long>): Long {
        var total = 0L
        for (i in 1 until values.size) {
            val d = values[i] - values[i - 1]
            total += if (d >= 0) d else values[i]
        }
        return total
    }

    fun alarm(events: List<DiagEvent>): AlarmSummary {
        val d = events.filter { it.type == EventType.ALARM }.mapNotNull { it.value }
        return AlarmSummary(
            count = d.size,
            avg = if (d.isEmpty()) null else d.average().toLong(),
            max = d.maxOrNull(),
            over1min = d.count { it > 60_000 },
        )
    }
}
