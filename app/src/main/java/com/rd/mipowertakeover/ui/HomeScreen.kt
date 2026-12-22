package com.rd.mipowertakeover.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.rd.mipowertakeover.AppInfo
import com.rd.mipowertakeover.DiagViewModel
import com.rd.mipowertakeover.MainViewModel
import com.rd.mipowertakeover.R
import com.rd.mipowertakeover.policy.PowerPolicy
import com.rd.mipowertakeover.shell.AdbShell
import com.rd.mipowertakeover.shell.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class Page { HOME, APPS, SETUP, ADVANCED }

private val GREEN = Color(0xFF2E7D32)
private val AMBER = Color(0xFFB26A00)

@Composable
fun MainScreen(vm: MainViewModel, diagVm: DiagViewModel) {
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    val home = { page = Page.HOME }
    val leaveApps = { vm.commitTargets(); page = Page.HOME }

    BackHandler(page != Page.HOME) { if (page == Page.APPS) leaveApps() else home() }
    when (page) {
        Page.HOME -> HomeScreen(
            vm,
            onSetup = { page = Page.SETUP },
            onApps = { page = Page.APPS },
            onAdvanced = { page = Page.ADVANCED },
        )
        Page.APPS -> AppsScreen(vm, leaveApps)
        Page.SETUP -> SetupScreen(home)
        Page.ADVANCED -> AdvancedScreen(vm, diagVm, home, onPair = { page = Page.SETUP })
    }
}

// ==================== 首頁 ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(vm: MainViewModel, onSetup: () -> Unit, onApps: () -> Unit, onAdvanced: () -> Unit) {
    val shell by vm.shellState.collectAsState()
    val applied by vm.applied.collectAsState()
    val targets by vm.targets.collectAsState()
    val apps by vm.apps.collectAsState()
    val status by vm.appStatus.collectAsState()
    val busy by vm.busy.collectAsState()
    val failures by vm.failures.collectAsState()
    val needReboot by vm.needReboot.collectAsState()
    val limited by AdbShell.limited.collectAsState()
    val running by vm.running.collectAsState()
    val waking by vm.waking.collectAsState()
    var confirmStop by remember { mutableStateOf(false) }

    val ready = shell == Shell.State.READY
    val a = applied

    // 首頁顯示時每 5 秒更新一次執行狀態
    LaunchedEffect(ready, targets) {
        while (ready) {
            if (AdbShell.visible) vm.refreshRunning()
            delay(5_000)
        }
    }

    // 系統可能在重開機或更新後拿掉設定。只在讀得到狀態時判斷。
    val lost = a?.count { status[it]?.inDozeWhitelist == false } ?: 0

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Mi Power Takeover") },
                actions = { TextButton(onClick = onAdvanced) { Text("進階") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                shell == Shell.State.NEED_SETUP && a == null -> Hero(
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    "讓重要的 App 準時通知你",
                    "小米手機會在背景關掉 App，讓你漏掉訊息。先做一次設定，約 2 分鐘。",
                    "開始設定", true, busy, onSetup,
                )
                a == null -> Hero(
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    "還沒開始保護",
                    if (targets.isEmpty()) "先選擇要保護的 App" else "已選 ${targets.size} 個 App，按下面的按鈕開始",
                    "開始保護", ready && targets.isNotEmpty(), busy, vm::apply,
                )
                lost > 0 -> Hero(
                    AMBER, "有 $lost 個 App 的保護失效了", "系統把設定拿掉了，重新套用一次就好",
                    "重新套用", ready, busy, vm::apply,
                )
                a != targets -> Hero(
                    AMBER, "App 清單有變更", "套用後才會生效", "套用變更", ready, busy, vm::apply,
                )
                else -> Hero(
                    GREEN, "保護中", "已設定系統不要在背景關掉這 ${a.size} 個 App", null, false, busy,
                ) {}
            }

            if (shell == Shell.State.OFFLINE) OfflineNotice(needed = a == null || lost > 0 || a != targets)
            if (shell == Shell.State.NEED_SETUP && a != null) {
                Notice("要修改設定，需要重新配對一次。目前的保護不受影響。", "重新配對", onSetup)
            }
            if (shell == Shell.State.CONNECTING) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("連線中…", Modifier.padding(start = 12.dp))
                }
            }
            if (limited && ready && !Shell.viaShizuku) {
                val context = LocalContext.current
                Notice(
                    "還差一個開關：請在開發者選項打開「USB 偵錯（安全設定）」，再回到這裡。",
                    "前往打開",
                ) { openDeveloperOptions(context) }
            }
            if (failures > 0) Notice("有 $failures 項設定沒有成功", "查看原因", onAdvanced)
            if (a != null && needReboot) Notice("請重新開機一次，讓保護完全生效。", null) {}

            if (shell != Shell.State.NEED_SETUP || a != null) {
                val byPkg = remember(apps) { apps.associateBy { it.pkg } }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("保護的 App", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = onApps, enabled = ready && !busy) { Text("選擇") }
                        }
                        if (ready && running != null && targets.isNotEmpty()) {
                            Text(
                                "${targets.count { it in running.orEmpty() }} / ${targets.size} 個正在執行",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        targets.sortedBy { byPkg[it]?.label ?: it }.forEach { pkg ->
                            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                AppIcon(pkg)
                                Text(byPkg[pkg]?.label ?: pkg, Modifier.weight(1f).padding(horizontal = 12.dp))
                                RunningState(
                                    alive = if (ready) running?.contains(pkg) else null,
                                    waking = pkg in waking,
                                ) { vm.start(pkg) }
                            }
                        }
                    }
                }
            }
            if (a != null) {
                TextButton(
                    onClick = { confirmStop = true },
                    enabled = ready && !busy,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) { Text("停止保護") }
            }
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("停止保護？") },
            text = { Text("手機會恢復成原本的省電設定，這些 App 可能又會漏掉通知。移除本 App 之前，請先停止保護。") },
            confirmButton = { TextButton(onClick = { confirmStop = false; vm.restore() }) { Text("停止保護") } },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("取消") } },
        )
    }
}

/** @param alive null = 目前無法得知 */
@Composable
private fun RunningState(alive: Boolean?, waking: Boolean, onStart: () -> Unit) {
    when {
        waking -> Text("啟動中…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        alive == null -> Unit
        alive -> Text("● 執行中", color = GREEN)
        else -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("○ 沒在執行", color = AMBER)
            TextButton(onClick = onStart) { Text("啟動") }
        }
    }
}

@Composable
private fun Hero(
    color: Color,
    title: String,
    text: String,
    button: String?,
    enabled: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(painterResource(R.drawable.ic_shield), null, Modifier.size(72.dp), tint = color)
            Spacer(Modifier.height(12.dp))
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
            Text(
                text,
                Modifier.padding(top = 4.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (button != null) {
                Button(
                    onClick = onClick,
                    enabled = enabled && !busy,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                ) { Text(button) }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
        }
    }
}

@Composable
private fun OfflineNotice(needed: Boolean) {
    val problem by AdbShell.problem.collectAsState()
    val context = LocalContext.current
    val tail = if (needed) "" else "目前的保護不受影響，要修改設定時才需要連線。"
    when (problem) {
        AdbShell.Problem.NO_WIFI ->
            Notice("請先連上 Wi‑Fi。$tail", "重試") { Shell.refresh() }
        AdbShell.Problem.WIRELESS_DEBUGGING_OFF ->
            Notice("請在開發者選項打開「無線偵錯」，再回到這裡。$tail", "前往打開") { openDeveloperOptions(context) }
        else -> Notice("暫時連不上。$tail", "重試") { Shell.refresh() }
    }
}

@Composable
internal fun Notice(text: String, button: String?, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(text)
            if (button != null) {
                OutlinedButton(onClick = onClick, modifier = Modifier.padding(top = 8.dp)) { Text(button) }
            }
        }
    }
}

@Composable
private fun AppIcon(pkg: String) {
    val pm = LocalContext.current.packageManager
    val icon by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            runCatching { pm.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()
        }
    }
    Box(Modifier.size(36.dp)) { icon?.let { Image(it, null, Modifier.size(36.dp)) } }
}

// ==================== 選擇 App ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppsScreen(vm: MainViewModel, onDone: () -> Unit) {
    val apps by vm.apps.collectAsState()
    val targets by vm.targets.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    // 只在進入畫面時把已選的排到前面，勾選時清單才不會跳動
    val initial = remember { targets }

    val shown = remember(apps, query, showSystem) {
        apps.filter { app: AppInfo ->
            app.pkg !in PowerPolicy.CORE_PACKAGES &&
                (showSystem || !app.system || app.pkg in initial) &&
                (query.isBlank() || app.label.contains(query, true) || app.pkg.contains(query, true))
        }.sortedByDescending { it.pkg in initial }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("選擇要保護的 App") },
                actions = { TextButton(onClick = onDone) { Text("完成") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp)) {
            Text(
                "只選會傳重要通知的 App 就好，選太多會比較耗電。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("搜尋") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (apps.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.pkg }) { app ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.toggleTarget(app.pkg) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIcon(app.pkg)
                        Text(app.label, Modifier.weight(1f).padding(horizontal = 12.dp))
                        Checkbox(checked = app.pkg in targets, onCheckedChange = { vm.toggleTarget(app.pkg) })
                    }
                }
                item {
                    TextButton(onClick = { showSystem = !showSystem }) {
                        Text(if (showSystem) "隱藏系統 App" else "找不到？顯示系統 App")
                    }
                }
            }
        }
    }
}
