package com.rd.mipowertakeover.ui

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.fillMaxWidth
import com.rd.mipowertakeover.InstallState
import com.rd.mipowertakeover.MainViewModel

// 有些檔案管理員不認得 APK，會標成一般的二進位檔
private val APK_TYPES = arrayOf("application/vnd.android.package-archive", "application/octet-stream")

@Composable
fun InstallCard(vm: MainViewModel, ready: Boolean) {
    val state by vm.install.collectAsState()
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let(vm::pickApk) }

    Section("安裝 APK") {
        Text(
            "用 ADB 安裝手機裡的 APK，和在電腦上執行 adb install 一樣",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (val s = state) {
            InstallState.Reading -> Busy("讀取檔案中…")
            is InstallState.Installing -> Busy("正在安裝 ${s.apk.label}，請留在這個畫面…")
            is InstallState.Done -> Text("✓ 已安裝 ${s.apk.label} ${s.apk.version}", color = Color(0xFF2E7D32))
            is InstallState.Failed -> Text("✗ ${s.reason}", color = Color(0xFFC62828))
            InstallState.Idle, is InstallState.Confirm -> Unit
        }
        val busy = state is InstallState.Reading || state is InstallState.Installing
        OutlinedButton(onClick = { picker.launch(APK_TYPES) }, enabled = ready && !busy) { Text("選擇 APK") }
    }

    (state as? InstallState.Confirm)?.let { s ->
        val a = s.apk
        AlertDialog(
            onDismissRequest = vm::cancelInstall,
            title = { Text(if (a.installed == null) "安裝 ${a.label}？" else "更新 ${a.label}？") },
            text = {
                val version = if (a.installed == null) a.version else "${a.installed} → ${a.version}"
                Text("${a.pkg}\n版本 $version\n大小 ${Formatter.formatFileSize(LocalContext.current, a.size)}")
            },
            // 從選檔畫面回來時會重新連線，連上才能按
            confirmButton = {
                TextButton(onClick = vm::installApk, enabled = ready) { Text(if (ready) "安裝" else "連線中…") }
            },
            dismissButton = { TextButton(onClick = vm::cancelInstall) { Text("取消") } },
        )
    }
}

@Composable
private fun Busy(text: String) {
    Text(text)
    LinearProgressIndicator(Modifier.fillMaxWidth())
}
