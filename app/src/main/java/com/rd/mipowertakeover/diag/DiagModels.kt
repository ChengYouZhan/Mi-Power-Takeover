package com.rd.mipowertakeover.diag

import org.json.JSONObject

enum class EventType(val label: String) {
    /** 定期快照：Doze、螢幕、各 App 存活與 Greezer 計數 */
    SNAPSHOT("快照"),
    /** Greezer 凍結了目標 App */
    FREEZE("凍結"),
    /** Greezer 解凍 */
    THAW("解凍"),
    /** ActivityManager 殺掉程序（am_kill） */
    KILL("被殺"),
    /** 程序結束（am_proc_died，可能是被殺或自行結束） */
    DIED("程序結束"),
    /** 兩次快照之間 PID 改變或程序消失 */
    PID_CHANGE("PID 變更"),
    /** 程序啟動（am_proc_start），附啟動原因，可看出是不是被 FCM 叫醒 */
    START("程序啟動"),
    /** Google Play 服務收到給目標 App 的 FCM 推播 */
    PUSH("FCM 推播"),
    /** 目標 App 的通知送達 */
    NOTIFY("通知"),
    /** 本機排程測試觸發 */
    ALARM("排程測試"),
    INFO("資訊"),
}

/**
 * 一筆診斷事件。
 * @param value 依類型而定：NOTIFY / ALARM 是延遲毫秒，其餘通常為 null
 * @param data  額外資料（快照的各 App 狀態）
 */
data class DiagEvent(
    val time: Long,
    val type: EventType,
    val pkg: String? = null,
    val msg: String = "",
    val value: Long? = null,
    val data: JSONObject? = null,
) {
    fun toJson(): String = JSONObject().apply {
        put("t", time)
        put("y", type.name)
        pkg?.let { put("p", it) }
        if (msg.isNotEmpty()) put("m", msg)
        value?.let { put("v", it) }
        data?.let { put("d", it) }
    }.toString()

    companion object {
        fun fromJson(line: String): DiagEvent? = runCatching {
            val o = JSONObject(line)
            DiagEvent(
                time = o.getLong("t"),
                type = EventType.valueOf(o.getString("y")),
                pkg = o.optString("p").ifEmpty { null },
                msg = o.optString("m"),
                value = if (o.has("v")) o.getLong("v") else null,
                data = o.optJSONObject("d"),
            )
        }.getOrNull()
    }
}

/** 快照中單一 App 的狀態 */
data class AppSnap(
    val pids: List<Int>,
    val frozen: Boolean,
    /** Greezer freezing record 的累計凍結次數；沒有紀錄時為 null */
    val gzCount: Long?,
    val gzRate: Double?,
) {
    val alive get() = pids.isNotEmpty()

    fun toJson() = JSONObject().apply {
        put("pids", pids.joinToString(","))
        put("frozen", frozen)
        gzCount?.let { put("gzCount", it) }
        gzRate?.let { put("gzRate", it) }
    }

    companion object {
        fun fromJson(o: JSONObject) = AppSnap(
            pids = o.optString("pids").split(',').mapNotNull { it.trim().toIntOrNull() },
            frozen = o.optBoolean("frozen"),
            gzCount = if (o.has("gzCount")) o.getLong("gzCount") else null,
            gzRate = if (o.has("gzRate")) o.getDouble("gzRate") else null,
        )
    }
}
