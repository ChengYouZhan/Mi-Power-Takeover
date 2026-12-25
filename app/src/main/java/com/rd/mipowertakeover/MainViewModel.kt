package com.rd.mipowertakeover

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Process
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rd.mipowertakeover.data.Prefs
import com.rd.mipowertakeover.policy.Install
import com.rd.mipowertakeover.policy.PolicyOptions
import com.rd.mipowertakeover.policy.PowerPolicy
import com.rd.mipowertakeover.policy.Step
import com.rd.mipowertakeover.shell.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AppInfo(val pkg: String, val label: String, val system: Boolean)

data class AppStatus(
    val inDozeWhitelist: Boolean,
    val bucket: String,
    val runAnyInBackground: String,
    val greezer: String,
)

/** 選好要安裝的 APK；installed = 手機上目前的版本，null 代表還沒安裝 */
data class ApkInfo(val label: String, val pkg: String, val version: String, val installed: String?, val size: Long)

sealed interface InstallState {
    data object Idle : InstallState
    data object Reading : InstallState
    data class Confirm(val apk: ApkInfo) : InstallState
    data class Installing(val apk: ApkInfo) : InstallState
    data class Done(val apk: ApkInfo) : InstallState
    data class Failed(val reason: String) : InstallState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)

    val shellState = Shell.state

    private val _apps = MutableStateFlow<List<AppInfo>>(emptyList())
    val apps: StateFlow<List<AppInfo>> = _apps.asStateFlow()

    private val _targets = MutableStateFlow(prefs.targets ?: emptySet())
    val targets: StateFlow<Set<String>> = _targets.asStateFlow()

    private val _options = MutableStateFlow(prefs.options)
    val options: StateFlow<PolicyOptions> = _options.asStateFlow()

    /** 全域狀態：標題 -> 值 */
    private val _global = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val global: StateFlow<List<Pair<String, String>>> = _global.asStateFlow()

    private val _appStatus = MutableStateFlow<Map<String, AppStatus>>(emptyMap())
    val appStatus: StateFlow<Map<String, AppStatus>> = _appStatus.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    /** 已套用的 App；null = 目前沒有保護 */
    private val _applied = MutableStateFlow(readApplied())
    val applied: StateFlow<Set<String>?> = _applied.asStateFlow()

    /** 正在執行的目標 App；null = 還不知道（未連線） */
    private val _running = MutableStateFlow<Set<String>?>(null)
    val running: StateFlow<Set<String>?> = _running.asStateFlow()

    /** 正在啟動中的 App */
    private val _waking = MutableStateFlow<Set<String>>(emptySet())
    val waking: StateFlow<Set<String>> = _waking.asStateFlow()

    /** 上次套用或還原時失敗的項目數 */
    private val _failures = MutableStateFlow(0)
    val failures: StateFlow<Int> = _failures.asStateFlow()

    private val _needReboot = MutableStateFlow(prefs.appliedBootCount == bootCount())
    val needReboot: StateFlow<Boolean> = _needReboot.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    init {
        // 連上後重新讀取完整的 App 清單
        viewModelScope.launch {
            Shell.state.collect {
                if (it == Shell.State.READY) {
                    loadApps()
                    refreshStatus()
                    _applied.value?.let { a ->
                        viewModelScope.launch {
                            Keeper.allowAutostart(prefs, a + PowerPolicy.SELF, ::log)
                            wake(a)
                        }
                    }
                }
            }
        }
        loadApps()
        // 用本 App 更新自己時程序會被系統結束，來不及刪暫存檔
        viewModelScope.launch(Dispatchers.IO) { apkFile.delete() }
    }

    // ---------- 使用者操作 ----------

    fun toggleTarget(pkg: String) {
        if (pkg in PowerPolicy.CORE_PACKAGES) return
        _targets.update { if (pkg in it) it - pkg else it + pkg }
        prefs.targets = _targets.value
    }

    fun setOptions(o: PolicyOptions) {
        _options.value = o
        prefs.options = o
    }

    /** 選完 App 後呼叫：已經在保護中就直接更新，不用再按一次 */
    fun commitTargets() {
        val a = _applied.value ?: return
        if (a != _targets.value && Shell.state.value == Shell.State.READY) apply()
    }

    fun clearLogs() { _logs.value = emptyList() }

    fun apply() = runExclusive("套用保活策略") {
        val first = _applied.value == null
        // 第一次套用前，先保存原始值，還原時才回得去
        if (!prefs.hasOriginalMillet) {
            val r = Shell.exec("settings get system ${PowerPolicy.MILLET_KEY}")
            if (!r.ok) {
                log("✗ 無法讀取原始 ${PowerPolicy.MILLET_KEY}，中止：${r.brief()}")
                _failures.value = 1
                return@runExclusive
            }
            prefs.saveOriginalMillet(r.out)
            log("已保存原始 ${PowerPolicy.MILLET_KEY} = ${r.out.trim()}")
        }

        val targets = _targets.value
        val released = prefs.appliedTargets - targets
        val steps = PowerPolicy.applySteps(targets, _options.value, prefs.originalMillet, released)
        _failures.value = runSteps(steps) +
            Keeper.allowAutostart(prefs, targets + PowerPolicy.SELF, ::log)
        Keeper.restoreAutostart(prefs, released, ::log)
        prefs.appliedTargets = targets
        _applied.value = readApplied()
        if (_options.value.disableNativeFreezer) {
            log("提醒：原生 freezer 的變更要重開機才會生效")
            if (first) {
                prefs.appliedBootCount = bootCount()
                _needReboot.value = true
            }
        }
        wake(targets)
        collectStatus()
    }

    fun restore() = runExclusive("還原為原廠設定") {
        val pkgs = prefs.appliedTargets + _targets.value
        runSteps(PowerPolicy.restoreSteps(pkgs, prefs.originalMillet))
        Keeper.restoreAutostart(prefs, prefs.autostart.keys, ::log)
        prefs.clearOriginalMillet()
        prefs.appliedTargets = emptySet()
        prefs.appliedBootCount = -1
        _applied.value = null
        _failures.value = 0
        _needReboot.value = false
        log("提醒：建議重開機，讓 freezer 設定完全恢復")
        collectStatus()
    }

    fun refreshStatus() = runExclusive("重新檢查狀態") { collectStatus() }

    suspend fun refreshRunning() {
        Keeper.running(_targets.value)?.let { _running.value = it }
    }

    /** 啟動單一 App；背景叫不起來時才直接打開它的畫面 */
    fun start(pkg: String) {
        if (pkg in _waking.value) return
        viewModelScope.launch {
            if (pkg in wake(setOf(pkg))) {
                val app = getApplication<Application>()
                app.packageManager.getLaunchIntentForPackage(pkg)
                    ?.let { app.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
    }

    // ---------- 安裝 APK ----------

    private val _install = MutableStateFlow<InstallState>(InstallState.Idle)
    val install: StateFlow<InstallState> = _install.asStateFlow()

    /** 暫存在 shell 也讀得到的 App 專屬資料夾，裝完就刪 */
    private val apkFile: File
        get() = File(getApplication<Application>().getExternalFilesDir(null), "install.apk")

    fun pickApk(uri: Uri) {
        if (_install.value is InstallState.Reading || _install.value is InstallState.Installing) return
        _install.value = InstallState.Reading
        viewModelScope.launch {
            _install.value = withContext(Dispatchers.IO) {
                try {
                    val input = getApplication<Application>().contentResolver.openInputStream(uri)
                    checkNotNull(input) { "打不開檔案" }.use { i -> apkFile.outputStream().use { i.copyTo(it) } }
                    readApk(apkFile)?.let { InstallState.Confirm(it) }
                        ?: InstallState.Failed("這不是可以安裝的 APK（不支援 .apks、.xapk）")
                } catch (e: Exception) {
                    InstallState.Failed("讀取檔案失敗：${e.message ?: e}")
                }.also { if (it is InstallState.Failed) apkFile.delete() }
            }
        }
    }

    fun cancelInstall() {
        if (_install.value !is InstallState.Confirm) return
        _install.value = InstallState.Idle
        viewModelScope.launch(Dispatchers.IO) { apkFile.delete() }
    }

    fun installApk() {
        val apk = (_install.value as? InstallState.Confirm)?.apk ?: return
        _install.value = InstallState.Installing(apk)
        viewModelScope.launch {
            val file = apkFile
            val r = try {
                Shell.exec(Install.command(file.path, apk.size, Process.myUid() / 100_000), INSTALL_TIMEOUT_MS)
            } finally {
                withContext(Dispatchers.IO) { file.delete() }
            }
            log(if (r.ok) "✓ 已安裝 ${apk.pkg} ${apk.version}" else "✗ 安裝 ${apk.pkg} 失敗\n   ${r.brief()}")
            _install.value =
                if (r.ok) InstallState.Done(apk) else InstallState.Failed("安裝失敗：${Install.explain(r.brief())}")
            if (r.ok) loadApps()
        }
    }

    private fun readApk(file: File): ApkInfo? {
        val pm = getApplication<Application>().packageManager
        val info = pm.getPackageArchiveInfo(file.path, 0) ?: return null
        val app = info.applicationInfo ?: return null
        app.sourceDir = file.path
        app.publicSourceDir = file.path
        return ApkInfo(
            label = app.loadLabel(pm).toString(),
            pkg = info.packageName,
            version = info.versionName ?: info.longVersionCode.toString(),
            installed = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
                ?.let { it.versionName ?: it.longVersionCode.toString() },
            size = file.length(),
        )
    }

    // ---------- 內部 ----------

    private suspend fun wake(pkgs: Set<String>): Set<String> {
        val mine = pkgs - _waking.value
        _waking.update { it + mine }
        return try {
            Keeper.wake(prefs, mine, ::log)
        } finally {
            _waking.update { it - mine }
            refreshRunning()
        }
    }

    private fun readApplied(): Set<String>? = if (prefs.hasOriginalMillet) prefs.appliedTargets else null

    private fun bootCount() =
        Settings.Global.getInt(getApplication<Application>().contentResolver, Settings.Global.BOOT_COUNT, 0)

    private var loadJob: Job? = null

    /**
     * 讀取已安裝 App。
     * HyperOS 有自己的「取得應用程式清單」隱私權限，即使有 QUERY_ALL_PACKAGES，
     * getInstalledApplications 也只會回傳自己。所以連線後改用 shell 的 pm list packages。
     */
    private fun loadApps() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val pm = getApplication<Application>().packageManager
            val fromShell = shellPackages()
            val list = withContext(Dispatchers.IO) {
                val pkgs: Map<String, Boolean> = fromShell
                    ?: pm.getInstalledApplications(0).associate {
                        it.packageName to (it.flags and ApplicationInfo.FLAG_SYSTEM != 0)
                    }
                pkgs.map { (pkg, system) ->
                    AppInfo(
                        pkg = pkg,
                        label = runCatching {
                            pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
                        }.getOrDefault(pkg),
                        system = system,
                    )
                }.sortedBy { it.label.lowercase() }
            }
            _apps.value = list

            // 第一次啟動：預設勾選已安裝的常用 App。
            // 只在拿到完整清單（shell）時才做，避免把受限的空清單存成使用者選擇。
            if (prefs.targets == null && fromShell != null) {
                val installed = list.map { it.pkg }.toSet()
                _targets.value = PowerPolicy.DEFAULT_TARGETS.filter { it in installed }.toSet()
                prefs.targets = _targets.value
            }
        }
    }

    /** 用 shell 取得套件清單：套件名稱 -> 是否為系統 App；未連線時回傳 null */
    private suspend fun shellPackages(): Map<String, Boolean>? {
        if (Shell.state.value != Shell.State.READY) return null
        val sys = Shell.exec("pm list packages -s")
        val third = Shell.exec("pm list packages -3")
        if (!sys.ok || !third.ok) return null
        fun parse(out: String) = out.lineSequence()
            .map { it.trim().removePrefix("package:") }
            .filter { PowerPolicy.isValidPackage(it) }
        return parse(sys.out).associateWith { true } + parse(third.out).associateWith { false }
    }

    private fun runExclusive(title: String, block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            log("=== $title ===")
            try {
                block()
            } catch (t: Throwable) {
                log("✗ 發生錯誤：$t")
            } finally {
                _busy.value = false
            }
        }
    }

    /** @return 失敗的項目數 */
    private suspend fun runSteps(steps: List<Step>): Int {
        var fail = 0
        for (s in steps) {
            val r = Shell.exec(s.cmd)
            if (r.ok) {
                log("✓ ${s.label}")
            } else {
                fail++
                log("✗ ${s.label}（code ${r.code}）${r.brief().let { if (it.isEmpty()) "" else "\n   $it" }}")
            }
        }
        log("完成：${steps.size - fail} 成功，$fail 失敗")
        return fail
    }

    private suspend fun collectStatus() {
        suspend fun get(cmd: String) = Shell.exec(cmd).let { if (it.ok) it.out.trim() else "（讀取失敗）" }

        val disabled = get("pm list packages -d")
        val all = get("pm list packages")
        fun pkgState(p: String) = when {
            disabled.lineSequence().any { it.trim() == "package:$p" } -> "已停用"
            all.lineSequence().any { it.trim() == "package:$p" } -> "啟用中"
            else -> "未安裝"
        }

        _global.value = listOf(
            "系統" to get("echo \"\$(getprop ro.mi.os.version.name) / Android \$(getprop ro.build.version.release)\""),
            PowerPolicy.MILLET_KEY to get("settings get system ${PowerPolicy.MILLET_KEY}"),
            "原生 freezer (use_freezer)" to get("device_config get activity_manager_native_boot use_freezer"),
            "device_config 同步鎖定" to get("device_config get_sync_disabled_for_tests"),
            "phantom process 監控" to get("settings get global settings_enable_monitor_phantom_procs"),
            "PowerKeeper" to pkgState(PowerPolicy.POWERKEEPER),
            "Joyose" to pkgState(PowerPolicy.JOYOSE),
        )

        val doze = get("dumpsys deviceidle whitelist")
        val greezer = get("dumpsys greezer 2>/dev/null")
        val pkgs = (PowerPolicy.CORE_PACKAGES + _targets.value).distinct()
        _appStatus.value = pkgs.associateWith { p ->
            AppStatus(
                inDozeWhitelist = PowerPolicy.inDozeWhitelist(doze, p),
                bucket = PowerPolicy.bucketName(get("am get-standby-bucket $p")),
                runAnyInBackground = get("cmd appops get $p RUN_ANY_IN_BACKGROUND")
                    .lineSequence().firstOrNull { "RUN_ANY_IN_BACKGROUND:" in it }
                    ?.substringAfter(':')?.substringBefore(';')?.trim()
                    ?: "default",
                greezer = greezer.lineSequence().firstOrNull { p in it }?.trim()?.take(160) ?: "—",
            )
        }
        log("狀態已更新")
    }

    private fun log(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _logs.update { (it + "[$time] $msg").takeLast(500) }
    }

    private companion object {
        const val INSTALL_TIMEOUT_MS = 5 * 60_000L
    }
}
