package com.rd.mipowertakeover.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.rd.mipowertakeover.AppStatus
import com.rd.mipowertakeover.DiagViewModel
import com.rd.mipowertakeover.MainViewModel
import com.rd.mipowertakeover.shell.AdbShell
import com.rd.mipowertakeover.shell.Shell
import com.rd.mipowertakeover.shell.ShizukuShell
import kotlinx.coroutines.launch

/** 進階：給想看細節的人。一般使用者只需要首頁。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdvancedScreen(vm: MainViewModel, diagVm: DiagViewModel, onBack: () -> Unit, onPair: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("設定", "診斷", "紀錄")
    val apps by vm.apps.collectAsState()
    val labels = remember(apps) { apps.associate { it.pkg to it.label } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("進階") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab) {
                tabs.forEachIndexed { i, t ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
                }
            }
            when (tab) {
                0 -> ControlTab(vm, onPair)
                1 -> DiagTab(diagVm, labels)
                else -> LogsTab(vm)
            }
        }
    }
}

// ==================== 控制 ====================

@Composable
private fun ControlTab(vm: MainViewModel, onPair: () -> Unit) {
    val state by vm.shellState.collectAsState()
    val options by vm.options.collectAsState()
    val busy by vm.busy.collectAsState()
    val global by vm.global.collectAsState()
    val appStatus by vm.appStatus.collectAsState()
    val apps by vm.apps.collectAsState()

    val ready = state == Shell.State.READY
    val labels = remember(apps) { apps.associate { it.pkg to it.label } }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ConnectionCard(state, onPair)
        InstallCard(vm, ready)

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

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::apply, enabled = ready && !busy) { Text("套用") }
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
}

@Composable
private fun ConnectionCard(state: Shell.State, onPair: () -> Unit) {
    val shizuku by ShizukuShell.state.collectAsState()
    Section("連線") {
        when (state) {
            Shell.State.READY -> Text(
                if (Shell.viaShizuku) "已連線（Shizuku）" else "已連線（內建無線偵錯）",
                color = Color(0xFF2E7D32),
            )
            Shell.State.CONNECTING -> Text("連線中…")
            Shell.State.OFFLINE -> Text("目前沒有連線")
            Shell.State.NEED_SETUP -> Text("尚未設定")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state != Shell.State.READY) OutlinedButton(onClick = Shell::refresh) { Text("重新連線") }
            if (!Shell.viaShizuku) OutlinedButton(onClick = onPair) { Text("重新配對") }
            if (shizuku == ShizukuShell.State.NEED_PERMISSION) {
                OutlinedButton(onClick = ShizukuShell::requestPermission) { Text("改用 Shizuku") }
            }
        }
        UsbDebuggingRow()
    }
}

@Composable
private fun UsbDebuggingRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(AdbShell.usbDebuggingOn()) }
    var switching by remember { mutableStateOf(false) }
    // 使用者也可能從系統設定切換，跟著系統的值更新
    DisposableEffect(Unit) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                on = AdbShell.usbDebuggingOn()
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ADB_ENABLED), false, observer,
        )
        on = AdbShell.usbDebuggingOn()
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    OptionRow(
        "USB 偵錯",
        "本 App 用不到，可以關掉。關掉後電腦無法用 adb 連線，Shizuku 也可能停止",
        on,
    ) {
        if (!switching) scope.launch {
            switching = true
            if (!AdbShell.setUsbDebugging(it)) {
                Toast.makeText(context, "沒有權限，請先完成配對", Toast.LENGTH_SHORT).show()
            }
            switching = false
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
internal fun Section(title: String, content: @Composable () -> Unit) {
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
