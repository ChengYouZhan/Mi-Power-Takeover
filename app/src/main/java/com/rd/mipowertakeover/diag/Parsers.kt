package com.rd.mipowertakeover.diag

import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 解析 shell 指令輸出。全部是純函式，格式依 HyperOS 3（Android 16）實機輸出撰寫，有單元測試。
 */
object Parsers {

    /** `pm list packages -U`：`package:com.x uid:10299,99910299` → 套件 -> 主要 uid */
    fun uidMap(out: String): Map<String, Int> = out.lineSequence().mapNotNull { line ->
        val pkg = line.substringAfter("package:", "").substringBefore(' ').trim()
        val uid = line.substringAfter("uid:", "").split(',').firstOrNull()?.trim()?.toIntOrNull()
        if (pkg.isEmpty() || uid == null) null else pkg to uid
    }.toMap()

    /** `pidof`：可能有多個 PID（例如雙開的 user 999） */
    fun pids(out: String): List<Int> =
        out.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }

    /** dumpsys greezer 的 `Frozen processes:[7488, 9161]` */
    fun frozenPids(dump: String): Set<Int> {
        val line = dump.lineSequence().firstOrNull { it.trimStart().startsWith("Frozen processes:") }
            ?: return emptySet()
        return line.substringAfter('[').substringBefore(']')
            .split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
    }

    data class GzHistory(
        val time: Long,
        val freeze: Boolean,
        val uids: List<Int>,
        val reason: String,
    )

    private val HISTORY_LINE = Regex("""^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?) - (.*)$""")

    /**
     * Greezer History，例如：
     * - `… - FZ uid = 10271 pid = [ 6499 ] reason : repeat caller : 8`
     * - `… - THAW uid = 10325 pid = [ 9161 ]  reason : Sync Binder4 caller : 1000`
     * - `… - LM FZ [10528] uid = [ 10119 10391 … ]`（啟動 10528 時凍結了清單中的 uid）
     * - `… - LM timeout THAW uid = [ 10119 … ]`
     */
    fun greezerHistory(dump: String, zone: ZoneId = ZoneId.systemDefault()): List<GzHistory> =
        dump.lineSequence().mapNotNull { raw ->
            val m = HISTORY_LINE.find(raw.trim()) ?: return@mapNotNull null
            val rest = m.groupValues[2]
            val freeze = when {
                rest.startsWith("LM FZ") || rest.startsWith("FZ") -> true
                rest.contains("THAW") -> false
                else -> return@mapNotNull null
            }
            val uidPart = rest.substringAfter("uid = ", "")
            if (uidPart.isEmpty()) return@mapNotNull null
            val uidText = if (uidPart.startsWith("[")) uidPart.substringAfter('[').substringBefore(']')
            else uidPart.substringBefore(' ')
            val uids = uidText.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
            val reason = when {
                "reason : " in rest -> rest.substringAfter("reason : ").substringBefore(" caller").trim()
                rest.startsWith("LM FZ") -> "啟動其他 App 時一併凍結"
                rest.startsWith("LM timeout") -> "啟動模式逾時解凍"
                else -> ""
            }
            val time = runCatching {
                LocalDateTime.parse(m.groupValues[1]).atZone(zone).toInstant().toEpochMilli()
            }.getOrNull() ?: return@mapNotNull null
            GzHistory(time, freeze, uids, reason)
        }.toList()

    data class GzRecord(
        val pkg: String,
        val uid: Int,
        val frozenTime: Long,
        val activeTime: Long,
        val count: Long,
        val thawReason: String,
        val rate: Double,
    )

    private val RECORD_LINE = Regex(
        """pkg:\s+(\S+)\s+uid:\s+(\d+)\s+frozenTime:\s+(\d+)\s+activeTime:\s+(\d+)\s+count:\s+(\d+)\s+thawReason:\s+\{(.*?)\}\s+rate:\s+([\d.]+)"""
    )

    /** `******** freezing record ********` 區塊：每個 App 的累計凍結統計 */
    fun freezingRecords(dump: String): Map<String, GzRecord> =
        RECORD_LINE.findAll(dump).associate { m ->
            val g = m.groupValues
            g[1] to GzRecord(g[1], g[2].toInt(), g[3].toLong(), g[4].toLong(), g[5].toLong(), g[6], g[7].toDouble())
        }

    enum class AmKind { KILL, DIED, START }

    /**
     * @param reason KILL：殺掉的原因；START：啟動原因與元件，例如 `broadcast {pkg/.Receiver}`
     */
    data class AmEvent(val time: Long, val kind: AmKind, val pid: Int, val proc: String, val reason: String) {
        val kill get() = kind == AmKind.KILL
    }

    private val AM_LINE = Regex("""^\s*(\d+)\.(\d{1,3})\d*\s+\d+\s+\d+\s+\w\s+(am_kill|am_proc_died|am_proc_start)\s*:\s*\[(.*)]""")

    /**
     * `logcat -b events -v epoch`：
     * - am_kill：`[user,pid,proc,adj,reason,pss]`
     * - am_proc_died：`[user,pid,proc,adj,procState]`
     * - am_proc_start：`[user,pid,uid,proc,hostingType,{component}]`
     */
    fun amEvents(out: String): List<AmEvent> = out.lineSequence().mapNotNull { line ->
        val m = AM_LINE.find(line) ?: return@mapNotNull null
        val sec = m.groupValues[1].toLong()
        val ms = m.groupValues[2].padEnd(3, '0').toLong()
        val time = sec * 1000 + ms
        val body = m.groupValues[4]
        val f = body.split(',')
        val pid = f.getOrNull(1)?.trim()?.toIntOrNull() ?: return@mapNotNull null
        when (m.groupValues[3]) {
            "am_kill" -> AmEvent(time, AmKind.KILL, pid, f.getOrNull(2)?.trim() ?: return@mapNotNull null, f.getOrNull(4)?.trim().orEmpty())
            "am_proc_died" -> AmEvent(time, AmKind.DIED, pid, f.getOrNull(2)?.trim() ?: return@mapNotNull null, "")
            else -> {
                val proc = f.getOrNull(3)?.trim() ?: return@mapNotNull null
                val type = f.getOrNull(4)?.trim().orEmpty()
                val component = body.substringAfter('{', "").substringBefore('}')
                AmEvent(time, AmKind.START, pid, proc, listOf(type, component).filter { it.isNotEmpty() }.joinToString(" "))
            }
        }
    }.toList()

    /** 啟動原因是不是 FCM 喚醒（Firebase / GCM 的 receiver 或 service） */
    fun isPushStart(reason: String) =
        Regex("(?i)firebase|messaging|gcm|c2dm|fcm").containsMatchIn(reason)

    // ---------- FCM ----------

    enum class FcmResult(val label: String) {
        OK("已交給 App"),
        NO_RESPONSE("已交給 App（App 未回報）"),
        STOPPED("送不進去：App 處於停止狀態"),
        FAILED("送不進去"),
    }

    /** FCM 收到的一則推播 */
    data class FcmMsg(val time: Long, val pkg: String, val id: String, val result: FcmResult?, val priority: String?)

    private val FCM_TIME = Regex("""^(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})\.(\d{3}) net=-?\d+: (.*)$""")

    /**
     * `dumpsys activity service com.google.android.gms/.gcm.GcmService` 的事件紀錄：
     * - `12-11 19:02:35.453 net=0: Received com.shopee.tw 0:1796…%602d…`
     * - `… Successful broadcast to com.google.android.gm (id=0:… time=45ms priority=HIGH)`
     * - `… No response to broadcast from com.shopee.tw (id=… time=8ms priority=NORMAL)`
     * - `… Failed to broadcast to stopped app org.telegram.messenger.web (id=… time=2ms priority=HIGH)`
     * 時間沒有年份：用 [now] 的年份，若結果在未來超過一天就算去年。
     */
    fun fcmLog(dump: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<FcmMsg> {
        val year = java.time.Instant.ofEpochMilli(now).atZone(zone).year
        val received = LinkedHashMap<String, FcmMsg>()
        for (raw in dump.lineSequence()) {
            val m = FCM_TIME.find(raw.trim()) ?: continue
            val g = m.groupValues
            val text = g[7]
            fun time(y: Int) = runCatching {
                LocalDateTime.of(y, g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt() * 1_000_000)
                    .atZone(zone).toInstant().toEpochMilli()
            }.getOrNull()
            if (text.startsWith("Received ")) {
                val parts = text.removePrefix("Received ").trim().split(Regex("\\s+"))
                if (parts.size < 2) continue
                var t = time(year) ?: continue
                if (t > now + 86_400_000) t = time(year - 1) ?: continue
                received[parts[1]] = FcmMsg(t, parts[0], parts[1], null, null)
                continue
            }
            if (!text.contains("broadcast") || !text.contains("(id=")) continue
            val id = text.substringAfter("(id=").substringBefore(' ')
            val prev = received[id] ?: continue
            val result = when {
                text.startsWith("Successful") -> FcmResult.OK
                text.startsWith("No response") -> FcmResult.NO_RESPONSE
                text.contains("stopped app") -> FcmResult.STOPPED
                else -> FcmResult.FAILED
            }
            val priority = text.substringAfter("priority=", "").substringBefore(')').ifEmpty { null }
            received[id] = prev.copy(result = result, priority = priority)
        }
        return received.values.toList()
    }

    /** 程序名稱是否屬於某套件（主程序或 `pkg:子程序`） */
    fun procBelongsTo(proc: String, pkg: String) = proc == pkg || proc.startsWith("$pkg:")

    /**
     * 訊息時間與通知時間相差小於這個值，就視為 App 把訊息時間設成「通知當下」（例如 LINE），
     * 不是伺服器端的送出時間。真正經過伺服器的推播不可能在這麼短的時間內送達。
     */
    const val MIN_REAL_LATENCY_MS = 250L

    /**
     * 計算通知延遲。
     * - 有 MessagingStyle 訊息時間（聊天 App）就用它，代表伺服器端的訊息時間
     * - 否則用 Notification.when；但很多 App 把 when 設成「現在」，差距太小就無法判斷
     * - LINE 等 App 的訊息時間也是「通知當下」，差距小於 [MIN_REAL_LATENCY_MS] 一樣無法判斷
     * @return 延遲毫秒與依據；無法判斷時回傳 null
     */
    fun latency(postTime: Long, whenTime: Long, msgTime: Long?): Pair<Long, String>? {
        val (sent, source) = when {
            msgTime != null && msgTime > 0 && postTime - msgTime >= MIN_REAL_LATENCY_MS -> msgTime to "訊息時間"
            msgTime != null && msgTime > 0 && postTime - msgTime < -60_000 -> return null
            whenTime > 0 && postTime - whenTime > 1_500 -> whenTime to "通知時間"
            else -> return null
        }
        val d = postTime - sent
        // 超過 3 天多半是舊訊息重新顯示，不列入
        if (d > 3 * 86_400_000L) return null
        return d to source
    }

    /** UsageEvents.Event 的類型值 */
    const val USAGE_RESUMED = 1
    const val USAGE_PAUSED = 2
    const val USAGE_STOPPED = 23

    /** 通知出現前多久內開啟過 App，就算「開啟 App 時才出現」 */
    const val OPENED_WINDOW_MS = 15_000L

    /**
     * 通知出現時，App 是否在前景或剛被開啟。
     * 這種通知通常是 App 開啟後跟伺服器同步、補發的，不是背景推播送達。
     * @param events 該 App 在通知之前的 (時間, UsageEvents 類型)，依時間排序
     */
    fun openedAt(events: List<Pair<Long, Int>>, postTime: Long): Boolean {
        val before = events.filter { it.first <= postTime && it.second in setOf(USAGE_RESUMED, USAGE_PAUSED, USAGE_STOPPED) }
        val last = before.lastOrNull() ?: return false
        if (last.second == USAGE_RESUMED) return true
        val lastResume = before.lastOrNull { it.second == USAGE_RESUMED } ?: return false
        return postTime - lastResume.first <= OPENED_WINDOW_MS
    }

    /** 毫秒轉成易讀文字 */
    fun duration(ms: Long): String = when {
        ms < 1_000 -> "${ms}ms"
        ms < 60_000 -> "%.1f 秒".format(ms / 1000.0)
        ms < 3_600_000 -> "%.1f 分".format(ms / 60_000.0)
        else -> "%.1f 小時".format(ms / 3_600_000.0)
    }
}
