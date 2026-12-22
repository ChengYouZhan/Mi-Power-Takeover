package com.rd.mipowertakeover.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rd.mipowertakeover.shell.AdbShell
import com.rd.mipowertakeover.shell.PairingService
import com.rd.mipowertakeover.shell.PairingService.Status
import kotlinx.coroutines.delay

private val isXiaomi = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)

private data class Checks(val wifi: Boolean, val developer: Boolean, val usbDebug: Boolean)

private fun check(c: Context): Checks {
    fun on(key: String) = Settings.Global.getInt(c.contentResolver, key, 0) == 1
    return Checks(
        AdbShell.onWifi(),
        on(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED),
        on(Settings.Global.ADB_ENABLED),
    )
}

/** 一次性設定。一次只展開一個步驟，做完會自動打勾、跳到下一步。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val status by PairingService.status.collectAsState()
    var checks by remember { mutableStateOf(check(context)) }
    var started by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { while (true) { checks = check(context); delay(1_000) } }
    LaunchedEffect(status) { if (started && status == Status.DONE) onDone() }

    fun begin() {
        started = true
        PairingService.start(context)
        openDeveloperOptions(context)
    }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) begin()
        else Toast.makeText(context, "需要通知權限，才能在通知裡輸入配對碼", Toast.LENGTH_LONG).show()
    }

    val current = when {
        !checks.wifi -> 1
        !checks.developer -> 2
        !checks.usbDebug -> 3
        else -> 4
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("一次性設定") },
                navigationIcon = { TextButton(onClick = onDone) { Text("返回") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StepCard(1, current, "連上 Wi‑Fi", "設定時需要 Wi‑Fi，不會用到外部網路。", "打開 Wi‑Fi 設定") {
                open(context, Intent(Settings.ACTION_WIFI_SETTINGS))
            }
            StepCard(
                2, current, "打開開發者選項",
                if (isXiaomi) "在「我的裝置」裡，連點「OS 版本」7 下，看到提示後回到這裡。"
                else "在「關於手機」裡，連點「版本號碼」7 下，看到提示後回到這裡。",
                "前往",
            ) { open(context, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
            StepCard(
                3, current, "打開偵錯開關",
                if (isXiaomi) "在開發者選項裡打開這兩個：\n• USB 偵錯\n• USB 偵錯（安全設定），需要插 SIM 卡並登入小米帳號\n完成後回到這裡。"
                else "在開發者選項裡打開「USB 偵錯」，再回到這裡。",
                "前往",
            ) { openDeveloperOptions(context) }
            StepCard(
                4, current, "配對",
                "按「開始配對」後會跳到開發者選項：\n" +
                    "1. 點「無線偵錯」並打開，跳出詢問時勾選「一律允許」\n" +
                    "2. 點「使用配對碼配對裝置」\n" +
                    "3. 不要關掉那個畫面，下拉通知，展開本 App 的通知，點「輸入配對碼」填入 6 位數字",
                if (status == Status.IDLE || status == Status.TIMEOUT) "開始配對" else "回到開發者選項",
            ) {
                if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else begin()
            }
            if (current == 4) PairingStatus(status) { PairingService.submit(context, it) }
        }
    }
}

@Composable
private fun StepCard(n: Int, current: Int, title: String, text: String, button: String, onClick: () -> Unit) {
    val done = n < current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (done) "✓" else "$n",
                    fontWeight = FontWeight.Bold,
                    color = if (done) Color(0xFF2E7D32) else MaterialTheme.colorScheme.primary,
                )
                Text(
                    title,
                    Modifier.padding(start = 12.dp),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (n > current) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (n == current) {
                Text(text, Modifier.padding(vertical = 12.dp))
                Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(button) }
            }
        }
    }
}

@Composable
private fun PairingStatus(status: Status, onCode: (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    when (status) {
        Status.SEARCHING -> Text("正在等待配對碼畫面…")
        Status.PAIRING -> Text("配對中…")
        Status.TIMEOUT -> Text("等太久了，請重新開始配對。")
        Status.FOUND, Status.WRONG_CODE -> {
            if (status == Status.WRONG_CODE) Text("配對沒有成功，請確認配對碼視窗還開著，再輸入一次。")
            // 分割畫面時可以直接在這裡輸入
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.filter(Char::isDigit).take(6) },
                    label = { Text("6 位數配對碼") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { onCode(code) }, enabled = code.length == 6) { Text("配對") }
            }
        }
        else -> Unit
    }
}

private fun open(c: Context, i: Intent) {
    runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { Toast.makeText(c, "打不開，請手動到系統設定", Toast.LENGTH_LONG).show() }
}

/** 打開開發者選項，並捲到「無線偵錯」；開發者選項還沒開時改開一般設定 */
internal fun openDeveloperOptions(c: Context) {
    val key = "toggle_adb_wireless"
    val i = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(":settings:fragment_args_key", key)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) })
    open(c, i)
}
