package com.rd.mipowertakeover.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rd.mipowertakeover.AppStatus
import com.rd.mipowertakeover.DiagViewModel
import com.rd.mipowertakeover.MainViewModel
import com.rd.mipowertakeover.policy.PowerPolicy
import com.rd.mipowertakeover.shell.ShizukuShell.State

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel, diagVm: DiagViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("控制", "應用程式", "診斷", "紀錄")
    val apps by vm.apps.collectAsState()
    val labels = remember(apps) { apps.associate { it.pkg to it.label } }

    Scaffold(
        topBar = { CenterAlignedTopAppBar(title = { Text("Mi Power Takeover") }) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab) {
                tabs.forEachIndexed { i, t ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
                }
            }
            when (tab) {
                0 -> ControlTab(vm)
                1 -> AppsTab(vm)
                2 -> DiagTab(diagVm, labels)
                else -> LogsTab(vm)
            }
        }
    }
}

// ==================== 控制 ====================

@Composable
private fun ControlTab(vm: MainViewModel) {
    val state by vm.shizukuState.collectAsState()
    val uid by vm.shizukuUid.collectAsState()
    val options by vm.options.collectAsState()
    val busy by vm.busy.collectAsState()
    val global by vm.global.collectAsState()
    val appStatus by vm.appStatus.collectAsState()
    val apps by vm.apps.collectAsState()
    val targets by vm.targets.collectAsState()
    var confirmRestore by remember { mutableStateOf(false) }

    val ready = state == State.READY
    val labels = remember(apps) { apps.associate { it.pkg to it.label } }

    // 連線成功時自動讀取一次狀態
    LaunchedEffect(ready) { if (ready) vm.refreshStatus() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ShizukuCard(state, uid, vm::requestShizukuPermission, vm::refreshShizuku)

        Section("選項") {
            OptionRow(
                "關閉原生 freezer",
                "Android 內建的凍結機制，重開機後生效",
                options.disableNativeFreezer,
            ) { vm.setOptions(options.copy(disableNativeFreezer = it)) }
            OptionRow(
                "關閉 phantom process killer",
                "避免 App 的子程序被系統清除",
                options.disablePhantomKiller,
            ) { vm.setOptions(options.copy(disablePhantomKiller = it)) }
            OptionRow(
                "停用 PowerKeeper ⚠",
                "拿掉小米省電策略層。可能讓省電模式、電量統計、更新率切換失效",
                options.disablePowerKeeper,
            ) { vm.setOptions(options.copy(disablePowerKeeper = it)) }
            OptionRow(
                "停用 Joyose ⚠",
                "停止小米雲端下發策略。可能影響遊戲效能調度",
                options.disableJoyose,
            ) { vm.setOptions(options.copy(disableJoyose = it)) }
        }

        Text(
            "目標：必要套件 ${PowerPolicy.CORE_PACKAGES.size} 個 + 自選 ${targets.size} 個（在「應用程式」分頁調整）",
            style = MaterialTheme.typography.bodySmall,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::apply, enabled = ready && !busy) { Text("套用") }
            OutlinedButton(onClick = { confirmRestore = true }, enabled = ready && !busy) { Text("還原") }
            OutlinedButton(onClick = vm::refreshStatus, enabled = ready && !busy) { Text("檢查狀態") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

        if (global.isNotEmpty()) {
            Section("系統狀態") {
                global.forEach { (k, v) -> KeyValue(k, v) }
            }
        }
        if (appStatus.isNotEmpty()) {
            Section("App 狀態") {
                appStatus.forEach { (pkg, s) ->
                    AppStatusRow(labels[pkg] ?: pkg, pkg, s)
                    HorizontalDivider()
                }
            }
        }
    }

    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text("還原為原廠設定？") },
            text = {
                Text("會移除免凍結清單與 Doze 白名單、恢復背景權限與 freezer，並重新啟用 PowerKeeper 和 Joyose。建議之後重開機。")
            },
            confirmButton = {
                TextButton(onClick = { confirmRestore = false; vm.restore() }) { Text("還原") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestore = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ShizukuCard(state: State, uid: Int, onRequest: () -> Unit, onRetry: () -> Unit) {
    val (text, color) = when (state) {
        State.READY -> "已連線（${if (uid == 0) "root" else if (uid == 2000) "shell / ADB" else "uid $uid"}）" to Color(0xFF2E7D32)
        State.CONNECTING -> "連線中…" to Color(0xFFF9A825)
        State.NEED_PERMISSION -> "尚未授權給本 App" to Color(0xFFF9A825)
        State.UNSUPPORTED -> "Shizuku 版本太舊，請更新" to Color(0xFFC62828)
        State.NOT_RUNNING -> "Shizuku 未執行：請先開啟 Shizuku 並用無線偵錯啟動" to Color(0xFFC62828)
    }
    Section("Shizuku") {
        Text(text, color = color, fontWeight = FontWeight.Medium)
        when (state) {
            State.NEED_PERMISSION -> Button(onClick = onRequest) { Text("授權") }
            State.NOT_RUNNING, State.UNSUPPORTED -> OutlinedButton(onClick = onRetry) { Text("重新偵測") }
            else -> Unit
        }
    }
}

@Composable
private fun OptionRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun AppStatusRow(label: String, pkg: String, s: AppStatus) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(label, fontWeight = FontWeight.Medium)
        Text(pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val good = Color(0xFF2E7D32)
        val bad = Color(0xFFC62828)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Doze 白名單 ${if (s.inDozeWhitelist) "✓" else "✗"}", color = if (s.inDozeWhitelist) good else bad, fontSize = 13.sp)
            Text("分組 ${s.bucket}", color = if (s.bucket in setOf("active", "exempted")) good else bad, fontSize = 13.sp)
            Text("背景 ${s.runAnyInBackground}", color = if (s.runAnyInBackground == "allow") good else bad, fontSize = 13.sp)
        }
        if (s.greezer != "—") {
            Text("Greezer: ${s.greezer}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
    }
}

// ==================== 應用程式 ====================

@Composable
private fun AppsTab(vm: MainViewModel) {
    val apps by vm.apps.collectAsState()
    val targets by vm.targets.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }

    val core = PowerPolicy.CORE_PACKAGES.toSet()
    val shown = remember(apps, targets, query, showSystem) {
        apps.filter { a ->
            (showSystem || !a.system || a.pkg in targets || a.pkg in core) &&
                (query.isBlank() || a.label.contains(query, true) || a.pkg.contains(query, true))
        }.sortedWith(compareByDescending<com.rd.mipowertakeover.AppInfo> { it.pkg in core || it.pkg in targets })
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("搜尋名稱或套件") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("已選 ${targets.size} 個", Modifier.weight(1f))
            Text("顯示系統 App")
            Spacer(Modifier.width(8.dp))
            Switch(checked = showSystem, onCheckedChange = { showSystem = it })
        }
        if (apps.isEmpty()) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.pkg }) { a ->
                val isCore = a.pkg in core
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !isCore) { vm.toggleTarget(a.pkg) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = isCore || a.pkg in targets,
                        onCheckedChange = { vm.toggleTarget(a.pkg) },
                        enabled = !isCore,
                    )
                    Column {
                        Text(a.label + if (isCore) "（必要）" else "")
                        Text(a.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

// ==================== 紀錄 ====================

@Composable
private fun LogsTab(vm: MainViewModel) {
    val logs by vm.logs.collectAsState()
    val listState = rememberLazyListState()
    LaunchedEffect(logs.size) { if (logs.isNotEmpty()) listState.animateScrollToItem(logs.lastIndex) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${logs.size} 筆", Modifier.weight(1f))
            TextButton(onClick = vm::clearLogs) { Text("清除") }
        }
        SelectionContainer {
            LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
                items(logs) { line ->
                    Text(
                        line,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = when {
                            "✗" in line -> Color(0xFFC62828)
                            line.contains("===") -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        }
    }
}

// ==================== 共用 ====================

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun KeyValue(k: String, v: String) {
    Column {
        Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(v.ifEmpty { "（空）" }, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
}
