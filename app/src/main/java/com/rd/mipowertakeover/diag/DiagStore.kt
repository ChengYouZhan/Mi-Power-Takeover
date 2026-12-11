package com.rd.mipowertakeover.diag

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

/**
 * 診斷事件存成 JSON Lines（每行一筆），保留 7 天。
 * App、背景 Worker、通知監聽、排程測試都在同一個程序，共用這個單例。
 */
class DiagStore private constructor(context: Context) {

    private val file = File(context.filesDir, "diag_events.jsonl")
    private val sp = context.getSharedPreferences("diag", Context.MODE_PRIVATE)

    private val _version = MutableStateFlow(0L)
    /** 每次寫入都會遞增，UI 據此重新載入 */
    val version: StateFlow<Long> = _version.asStateFlow()

    @Synchronized
    fun append(events: List<DiagEvent>) {
        if (events.isEmpty()) return
        file.appendText(events.joinToString("\n", postfix = "\n") { it.toJson() })
        if (file.length() > MAX_BYTES) prune()
        _version.value++
    }

    fun append(event: DiagEvent) = append(listOf(event))

    @Synchronized
    fun load(since: Long = 0): List<DiagEvent> {
        if (!file.exists()) return emptyList()
        // distinct：去掉完全相同的重複行（早期版本並行擷取時曾重複寫入）
        return file.readLines().distinct().mapNotNull { DiagEvent.fromJson(it) }
            .filter { it.time >= since }
            .sortedBy { it.time }
    }

    @Synchronized
    fun clear() {
        file.delete()
        sp.edit { clear() }
        _version.value++
    }

    private fun prune() {
        val cutoff = System.currentTimeMillis() - KEEP_MS
        val keep = file.readLines().filter { line ->
            DiagEvent.fromJson(line)?.let { it.time >= cutoff } ?: false
        }
        file.writeText(keep.joinToString("\n", postfix = if (keep.isEmpty()) "" else "\n"))
    }

    // ---------- 收集器的狀態（上次看到的 PID、處理到哪個時間點） ----------

    var lastPids: Map<String, List<Int>>
        get() = runCatching {
            val o = JSONObject(sp.getString("last_pids", "{}")!!)
            o.keys().asSequence().associateWith { k ->
                o.getString(k).split(',').mapNotNull { it.trim().toIntOrNull() }
            }
        }.getOrDefault(emptyMap())
        set(v) = sp.edit {
            putString("last_pids", JSONObject(v.mapValues { it.value.joinToString(",") }).toString())
        }

    var lastGreezerTime: Long
        get() = sp.getLong("last_gz", 0)
        set(v) = sp.edit { putLong("last_gz", v) }

    var lastLogcatTime: Long
        get() = sp.getLong("last_logcat", 0)
        set(v) = sp.edit { putLong("last_logcat", v) }

    var lastFcmTime: Long
        get() = sp.getLong("last_fcm", 0)
        set(v) = sp.edit { putLong("last_fcm", v) }

    /** 推播實驗：進行中的套件與開始時間；沒有進行中時 pkg 為 null */
    var experimentPkg: String?
        get() = sp.getString("exp_pkg", null)
        set(v) = sp.edit { if (v == null) remove("exp_pkg") else putString("exp_pkg", v) }

    var experimentStart: Long
        get() = sp.getLong("exp_start", 0)
        set(v) = sp.edit { putLong("exp_start", v) }

    var lastCollect: Long
        get() = sp.getLong("last_collect", 0)
        set(v) = sp.edit { putLong("last_collect", v) }

    companion object {
        private const val MAX_BYTES = 4L * 1024 * 1024
        private const val KEEP_MS = 7L * 86_400_000

        @Volatile
        private var instance: DiagStore? = null

        fun get(context: Context): DiagStore = instance ?: synchronized(this) {
            instance ?: DiagStore(context.applicationContext).also { instance = it }
        }
    }
}
