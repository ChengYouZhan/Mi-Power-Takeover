package com.rd.mipowertakeover.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import com.rd.mipowertakeover.DiagViewModel
import com.rd.mipowertakeover.DiagWindow
import com.rd.mipowertakeover.diag.AlarmTest
import com.rd.mipowertakeover.diag.AppSummary
import com.rd.mipowertakeover.diag.DiagEvent
import com.rd.mipowertakeover.diag.EventType
import com.rd.mipowertakeover.diag.Parsers
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val GOOD = Color(0xFF2E7D32)
private val WARN = Color(0xFFF9A825)
private val BAD = Color(0xFFC62828)

/** 時間軸的篩選 */
private enum class EventFilter(val label: String, val types: Set<EventType>) {
    PROBLEMS("問題", setOf(EventType.FREEZE, EventType.KILL, EventType.DIED, EventType.PID_CHANGE)),
    NOTIFY("通知", setOf(EventType.NOTIFY)),
    ALARM("排程測試", setOf(EventType.ALARM)),
    ALL("全部", EventType.entries.toSet()),
}

@Composable
fun DiagTab(vm: DiagViewModel, labels: Map<String, String>) {
    val flags by vm.flags.collectAsState()
    val window by vm.window.collectAsState()
    val apps by vm.apps.collectAsState()
    val alarm by vm.alarm.collectAsState()
    val events by vm.events.collectAsState()
    val busy by vm.busy.collectAsState()
    val message by vm.message.collectAsState()
    var filter by rememberSaveable { mutableStateOf(EventFilter.PROBLEMS) }

    val context = LocalContext.current
    LaunchedEffect(message) {
        message?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); vm.consumeMessage() }
    }

    val shown = remember(events, filter) {
        events.asReversed().filter { it.type in filter.types }.take(300)
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.width(0.dp)) }

        // ---- 權限與監控 ----
        item {
            DiagSection("監控") {
                val allGranted = flags.listener && flags.postNotifications && flags.exactAlarm
                FlagLine("通知監聽（計算推播延遲）", flags.listener)
                FlagLine("發送通知（排程測試用）", flags.postNotifications)
                FlagLine("精確鬧鐘（排程測試用）", flags.exactAlarm)
                if (!allGranted) {
                    Button(onClick = vm::grantAll, enabled = !busy) { Text("用 Shizuku 一鍵授權") }
                }
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("背景定期記錄")
                        Text(
                            "約每 15 分鐘擷取一次；Doze 中會被系統延後",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = flags.monitor, onCheckedChange = vm::setMonitor)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "上次擷取：" + if (flags.lastCollect == 0L) "從未" else fmtTime(flags.lastCollect),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = vm::captureNow, enabled = !busy) { Text("立即擷取") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }

        // ---- 排程測試 ----
        item {
            DiagSection("本機排程通知測試") {
                Text(
                    "定時用鬧鐘喚醒本 App 並發通知，測系統會不會準時喚醒被保活的 App。" +
                        "真正的推播（FCM）延遲請看下方各 App 的「通知延遲」，可用 Notification Test 或 LINE 實測。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (flags.alarmActive) {
                    Text("進行中：每 ${flags.alarmInterval} 分鐘，下一次 ${fmtTime(flags.alarmNextAt)}")
                    OutlinedButton(onClick = vm::stopAlarm) { Text("停止測試") }
                } else {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AlarmTest.INTERVALS.forEach { m ->
                            OutlinedButton(onClick = { vm.startAlarm(m) }) { Text("每 $m 分") }
                        }
                    }
                }
                if (alarm.count > 0) {
                    Text(
                        "${window.label}內 ${alarm.count} 次 · 平均延遲 ${alarm.avg?.let(Parsers::duration)} · " +
                            "最大 ${alarm.max?.let(Parsers::duration)} · 超過 1 分鐘 ${alarm.over1min} 次",
                        color = if (alarm.over1min > 0) BAD else GOOD,
                    )
                }
            }
        }

        // ---- 時間範圍 ----
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DiagWindow.entries.forEach { w ->
                    FilterChip(selected = w == window, onClick = { vm.setWindow(w) }, label = { Text(w.label) })
                }
            }
        }

        // ---- 各 App 摘要 ----
        item {
            DiagSection("各 App 狀況（${window.label}）") {
                if (apps.isEmpty()) Text("尚無資料，請先「立即擷取」")
                apps.forEachIndexed { i, a ->
                    if (i > 0) HorizontalDivider()
                    AppSummaryRow(labels[a.pkg] ?: a.pkg, a)
                }
            }
        }

        // ---- 時間軸 ----
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("事件時間軸", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.clear() }) { Text("清除全部") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EventFilter.entries.forEach { f ->
                    FilterChip(selected = f == filter, onClick = { filter = f }, label = { Text(f.label) })
                }
            }
        }
        if (shown.isEmpty()) {
            item { Text("這段時間沒有事件", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        // 不用事件內容當 key：內容完全相同的事件（同一毫秒）會造成重複 key 而閃退
        items(shown) { e ->
            EventRow(e, labels)
        }
        item { Spacer(Modifier.padding(bottom = 24.dp)) }
    }
}

@Composable
private fun FlagLine(text: String, ok: Boolean) {
    Row {
        Text(if (ok) "✓ " else "✗ ", color = if (ok) GOOD else BAD, fontWeight = FontWeight.Bold)
        Text(text)
    }
}

@Composable
private fun AppSummaryRow(label: String, a: AppSummary) {
    Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            val s = a.latest
            val (state, color) = when {
                s == null -> "—" to MaterialTheme.colorScheme.onSurfaceVariant
                s.frozen -> "凍結中" to BAD
                s.alive -> "存活" to GOOD
                else -> "未執行" to WARN
            }
            Text(state, color = color, fontSize = 13.sp)
        }
        val problems = a.freezeCount + a.kills + a.died + a.pidChanges
        Text(
            "凍結 ${a.freezeCount} 次 · 被殺 ${a.kills} · 程序結束 ${a.died} · PID 變更 ${a.pidChanges}" +
                (a.latest?.gzRate?.let { " · 凍結比例 %.0f%%".format(it * 100) } ?: ""),
            fontSize = 13.sp,
            color = if (problems > 0) BAD else GOOD,
        )
        if (a.notifies > 0) {
            val lat = if (a.latencies.isEmpty()) "無法計算延遲"
            else "平均 ${Parsers.duration(a.avgLatency!!)} · 最大 ${Parsers.duration(a.maxLatency!!)} · 超過 1 分鐘 ${a.slowCount} 則"
            Text(
                "通知 ${a.notifies} 則 · $lat",
                fontSize = 13.sp,
                color = if (a.slowCount > 0) BAD else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun EventRow(e: DiagEvent, labels: Map<String, String>) {
    val color = when (e.type) {
        EventType.FREEZE, EventType.KILL -> BAD
        EventType.DIED, EventType.PID_CHANGE -> WARN
        EventType.NOTIFY, EventType.ALARM -> if ((e.value ?: 0) > 60_000) BAD else GOOD
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column {
        Row {
            Text(fmtTime(e.time), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            Spacer(Modifier.width(8.dp))
            Text(e.type.label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            e.pkg?.let {
                Spacer(Modifier.width(8.dp))
                Text(labels[it] ?: it, fontSize = 12.sp)
            }
        }
        if (e.msg.isNotEmpty()) Text(e.msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DiagSection(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

private fun fmtTime(t: Long): String =
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(t))
