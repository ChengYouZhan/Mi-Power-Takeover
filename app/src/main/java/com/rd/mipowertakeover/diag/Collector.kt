package com.rd.mipowertakeover.diag

import android.content.Context
import com.rd.mipowertakeover.data.Prefs
import com.rd.mipowertakeover.shell.ShizukuShell
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * 透過 Shizuku 擷取一次診斷資料：
 * 1. 快照：各目標 App 的 PID、是否凍結中、Greezer 累計凍結次數；Doze、螢幕、電量
 * 2. PID 與上次快照比較 → 程序重啟或消失
 * 3. Greezer History（只保留約十幾分鐘）中與目標有關的凍結／解凍
 * 4. logcat events 中目標的 am_kill / am_proc_died / am_proc_start
 * 5. Google Play 服務的 FCM 紀錄中給目標的推播（紀錄只保留幾小時）
 */
object Collector {

    /** 第一次擷取時往回看多久的 logcat */
    private const val FIRST_LOOKBACK_MS = 6L * 3_600_000

    private suspend fun sh(cmd: String) = ShizukuShell.exec(cmd)
    private suspend fun out(cmd: String) = sh(cmd).let { if (it.ok) it.out else "" }

    /** UI 的「立即擷取」與背景 Worker 可能同時執行，必須排隊，否則會讀到同一個進度而重複記錄 */
    private val lock = Mutex()

    /** @return 新增的事件數；Shizuku 不可用時回傳 -1 */
    suspend fun collect(context: Context): Int = lock.withLock { collectLocked(context) }

    private suspend fun collectLocked(context: Context): Int {
        if (!ShizukuShell.awaitReady()) return -1

        val store = DiagStore.get(context)
        val targets = Prefs(context).allTargets()
        val now = System.currentTimeMillis()
        val events = mutableListOf<DiagEvent>()

        val uidMap = Parsers.uidMap(out("pm list packages -U"))
        val gz = out("dumpsys greezer")
        val frozenPids = Parsers.frozenPids(gz)
        val records = Parsers.freezingRecords(gz)

        // ---- 1. 快照 ----
        val snaps = targets.associateWith { pkg ->
            val pids = Parsers.pids(out("pidof $pkg"))
            val rec = records[pkg]
            AppSnap(
                pids = pids,
                frozen = pids.any { it in frozenPids },
                gzCount = rec?.count,
                gzRate = rec?.rate,
            )
        }
        val deep = out("dumpsys deviceidle get deep").trim().ifEmpty { "?" }
        val screen = out("dumpsys power | grep -m1 'mWakefulness='").substringAfter('=').trim().ifEmpty { "?" }
        val battery = out("dumpsys battery | grep -m1 'level:'").substringAfter(':').trim().ifEmpty { "?" }

        val alive = snaps.values.count { it.alive }
        val frozen = snaps.values.count { it.frozen }
        events += DiagEvent(
            time = now,
            type = EventType.SNAPSHOT,
            msg = "Doze $deep · 螢幕 $screen · 電量 $battery% · 存活 $alive/${snaps.size} · 凍結中 $frozen",
            data = JSONObject().apply {
                put("deep", deep)
                put("screen", screen)
                put("battery", battery)
                put("apps", JSONObject(snaps.mapValues { it.value.toJson() }))
            },
        )

        // ---- 2. PID 變化 ----
        val lastPids = store.lastPids
        for ((pkg, snap) in snaps) {
            val before = lastPids[pkg].orEmpty()
            when {
                before.isEmpty() -> Unit
                snap.pids.isEmpty() ->
                    events += DiagEvent(now, EventType.PID_CHANGE, pkg, "程序已不在（上次 PID ${before.joinToString()}）")
                before.none { it in snap.pids } ->
                    events += DiagEvent(now, EventType.PID_CHANGE, pkg, "程序重啟：PID ${before.joinToString()} → ${snap.pids.joinToString()}")
            }
        }
        store.lastPids = snaps.mapValues { it.value.pids }

        // ---- 3. Greezer History ----
        val uidToPkg = targets.mapNotNull { p -> uidMap[p]?.let { it to p } }.toMap()
        val history = Parsers.greezerHistory(gz)
        val lastGz = store.lastGreezerTime
        for (h in history) {
            if (h.time <= lastGz) continue
            for (uid in h.uids) {
                val pkg = uidToPkg[uid] ?: continue
                events += DiagEvent(
                    h.time,
                    if (h.freeze) EventType.FREEZE else EventType.THAW,
                    pkg,
                    h.reason,
                )
            }
        }
        history.maxOfOrNull { it.time }?.let { if (it > lastGz) store.lastGreezerTime = it }

        // ---- 4. logcat：am_kill / am_proc_died / am_proc_start ----
        val since = store.lastLogcatTime.takeIf { it > 0 } ?: (now - FIRST_LOOKBACK_MS)
        val sinceArg = "%d.%03d".format(since / 1000, since % 1000)
        // grep 沒有結果時 exit code 是 1，所以不檢查 ok
        val log = sh("logcat -b events -d -v epoch -T $sinceArg | grep -E 'am_kill|am_proc_died|am_proc_start'").out
        val am = Parsers.amEvents(log).filter { it.time > since }
        val killedPids = am.filter { it.kill }.map { it.pid }.toSet()
        var maxLog = since
        for (e in am) {
            maxLog = maxOf(maxLog, e.time)
            val pkg = targets.firstOrNull { Parsers.procBelongsTo(e.proc, it) } ?: continue
            if (e.kind == Parsers.AmKind.DIED && e.pid in killedPids) continue // am_kill 之後一定有 am_proc_died，不重複記
            events += when (e.kind) {
                Parsers.AmKind.KILL ->
                    DiagEvent(e.time, EventType.KILL, pkg, "${e.proc}（PID ${e.pid}）原因：${e.reason}")
                Parsers.AmKind.DIED ->
                    DiagEvent(e.time, EventType.DIED, pkg, "${e.proc}（PID ${e.pid}）")
                Parsers.AmKind.START -> DiagEvent(
                    e.time, EventType.START, pkg,
                    "${e.proc}（PID ${e.pid}）" +
                        (if (Parsers.isPushStart(e.reason)) "被 FCM 推播叫醒" else "啟動") +
                        "：${e.reason}",
                    data = JSONObject().put("push", Parsers.isPushStart(e.reason)).put("main", e.proc == pkg),
                )
            }
        }
        store.lastLogcatTime = maxOf(maxLog, now - 1_000)

        // ---- 5. FCM 紀錄 ----
        val fcmDump = sh("dumpsys activity service com.google.android.gms/.gcm.GcmService | grep -E 'Received |broadcast'").out
        val lastFcm = store.lastFcmTime
        val fcm = Parsers.fcmLog(fcmDump, now).filter { it.time > lastFcm }
        for (f in fcm) {
            if (f.pkg !in targets) continue
            events += DiagEvent(
                f.time, EventType.PUSH, f.pkg,
                listOfNotNull(f.result?.label ?: "已收到", f.priority?.let { "優先度 $it" }).joinToString(" · "),
                data = JSONObject().put("result", f.result?.name ?: "").put("id", f.id),
            )
        }
        fcm.maxOfOrNull { it.time }?.let { store.lastFcmTime = it }
        store.lastCollect = now

        store.append(events.sortedBy { it.time })
        return events.size
    }
}
