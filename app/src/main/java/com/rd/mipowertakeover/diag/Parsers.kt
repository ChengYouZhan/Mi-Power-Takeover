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

    data class AmEvent(val time: Long, val kill: Boolean, val pid: Int, val proc: String, val reason: String)

    private val AM_LINE = Regex("""^\s*(\d+)\.(\d{1,3})\d*\s+\d+\s+\d+\s+\w\s+(am_kill|am_proc_died)\s*:\s*\[(.*)]""")

    /**
     * `logcat -b events -v epoch`：
     * - am_kill：`[user,pid,proc,adj,reason,pss]`
     * - am_proc_died：`[user,pid,proc,adj,procState]`
     */
    fun amEvents(out: String): List<AmEvent> = out.lineSequence().mapNotNull { line ->
        val m = AM_LINE.find(line) ?: return@mapNotNull null
        val sec = m.groupValues[1].toLong()
        val ms = m.groupValues[2].padEnd(3, '0').toLong()
        val f = m.groupValues[4].split(',')
        val pid = f.getOrNull(1)?.trim()?.toIntOrNull() ?: return@mapNotNull null
        val proc = f.getOrNull(2)?.trim() ?: return@mapNotNull null
        val kill = m.groupValues[3] == "am_kill"
        AmEvent(sec * 1000 + ms, kill, pid, proc, if (kill) f.getOrNull(4)?.trim().orEmpty() else "")
    }.toList()

    /** 程序名稱是否屬於某套件（主程序或 `pkg:子程序`） */
    fun procBelongsTo(proc: String, pkg: String) = proc == pkg || proc.startsWith("$pkg:")

    /**
     * 計算通知延遲。
     * - 有 MessagingStyle 訊息時間（LINE 等聊天 App）就用它，代表伺服器端的訊息時間
     * - 否則用 Notification.when；但很多 App 把 when 設成「現在」，差距太小就無法判斷
     * @return 延遲毫秒與依據；無法判斷時回傳 null
     */
    fun latency(postTime: Long, whenTime: Long, msgTime: Long?): Pair<Long, String>? {
        val (sent, source) = when {
            msgTime != null && msgTime > 0 -> msgTime to "訊息時間"
            whenTime > 0 && postTime - whenTime > 1_500 -> whenTime to "通知時間"
            else -> return null
        }
        val d = postTime - sent
        // 時鐘誤差容忍 1 分鐘；超過 3 天多半是舊訊息重新顯示，不列入
        if (d < -60_000 || d > 3 * 86_400_000L) return null
        return d.coerceAtLeast(0) to source
    }

    /** 毫秒轉成易讀文字 */
    fun duration(ms: Long): String = when {
        ms < 1_000 -> "${ms}ms"
        ms < 60_000 -> "%.1f 秒".format(ms / 1000.0)
        ms < 3_600_000 -> "%.1f 分".format(ms / 60_000.0)
        else -> "%.1f 小時".format(ms / 3_600_000.0)
    }
}
