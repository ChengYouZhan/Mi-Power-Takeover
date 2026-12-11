package com.rd.mipowertakeover

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rd.mipowertakeover.data.Prefs
import com.rd.mipowertakeover.policy.PolicyOptions
import com.rd.mipowertakeover.policy.PowerPolicy
import com.rd.mipowertakeover.policy.Step
import com.rd.mipowertakeover.shell.ShizukuShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)

    val shizukuState = ShizukuShell.state
    val shizukuUid = ShizukuShell.uid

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

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    init {
        // Shizuku 連上後重新讀取完整的 App 清單
        viewModelScope.launch {
            ShizukuShell.state.collect { if (it == ShizukuShell.State.READY) loadApps() }
        }
        loadApps()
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

    fun requestShizukuPermission() = ShizukuShell.requestPermission()
    fun refreshShizuku() = ShizukuShell.refresh()
    fun clearLogs() { _logs.value = emptyList() }

    fun apply() = runExclusive("套用保活策略") {
        // 第一次套用前，先保存原始值，還原時才回得去
        if (!prefs.hasOriginalMillet) {
            val r = ShizukuShell.exec("settings get system ${PowerPolicy.MILLET_KEY}")
            if (!r.ok) {
                log("✗ 無法讀取原始 ${PowerPolicy.MILLET_KEY}，中止：${r.brief()}")
                return@runExclusive
            }
            prefs.saveOriginalMillet(r.out)
            log("已保存原始 ${PowerPolicy.MILLET_KEY} = ${r.out.trim()}")
        }

        val targets = _targets.value
        val released = prefs.appliedTargets - targets
        val steps = PowerPolicy.applySteps(targets, _options.value, prefs.originalMillet, released)
        runSteps(steps)
        prefs.appliedTargets = targets
        if (_options.value.disableNativeFreezer) log("提醒：原生 freezer 的變更要重開機才會生效")
        collectStatus()
    }

    fun restore() = runExclusive("還原為原廠設定") {
        val pkgs = prefs.appliedTargets + _targets.value
        runSteps(PowerPolicy.restoreSteps(pkgs, prefs.originalMillet))
        prefs.clearOriginalMillet()
        prefs.appliedTargets = emptySet()
        log("提醒：建議重開機，讓 freezer 設定完全恢復")
        collectStatus()
    }

    fun refreshStatus() = runExclusive("重新檢查狀態") { collectStatus() }

    // ---------- 內部 ----------

    private var loadJob: Job? = null

    /**
     * 讀取已安裝 App。
     * HyperOS 有自己的「取得應用程式清單」隱私權限，即使有 QUERY_ALL_PACKAGES，
     * getInstalledApplications 也只會回傳自己。所以 Shizuku 可用時改用 shell 的 pm list packages。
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

    /** 透過 Shizuku 取得套件清單：套件名稱 -> 是否為系統 App；Shizuku 不可用時回傳 null */
    private suspend fun shellPackages(): Map<String, Boolean>? {
        if (ShizukuShell.state.value != ShizukuShell.State.READY) return null
        val sys = ShizukuShell.exec("pm list packages -s")
        val third = ShizukuShell.exec("pm list packages -3")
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

    private suspend fun runSteps(steps: List<Step>) {
        var fail = 0
        for (s in steps) {
            val r = ShizukuShell.exec(s.cmd)
            if (r.ok) {
                log("✓ ${s.label}")
            } else {
                fail++
                log("✗ ${s.label}（code ${r.code}）${r.brief().let { if (it.isEmpty()) "" else "\n   $it" }}")
            }
        }
        log("完成：${steps.size - fail} 成功，$fail 失敗")
    }

    private suspend fun collectStatus() {
        suspend fun get(cmd: String) = ShizukuShell.exec(cmd).let { if (it.ok) it.out.trim() else "（讀取失敗）" }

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
}
