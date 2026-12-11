package com.rd.mipowertakeover

import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rd.mipowertakeover.data.Prefs
import com.rd.mipowertakeover.diag.AlarmSummary
import com.rd.mipowertakeover.diag.AlarmTest
import com.rd.mipowertakeover.diag.AppSummary
import com.rd.mipowertakeover.diag.Collector
import com.rd.mipowertakeover.diag.DiagEvent
import com.rd.mipowertakeover.diag.DiagStore
import com.rd.mipowertakeover.diag.Monitor
import com.rd.mipowertakeover.diag.NotifyListener
import com.rd.mipowertakeover.diag.Summary
import com.rd.mipowertakeover.shell.ShizukuShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 統計的時間範圍 */
enum class DiagWindow(val label: String, val ms: Long) {
    H1("1 小時", 3_600_000),
    H12("12 小時", 12 * 3_600_000),
    H24("24 小時", 24 * 3_600_000),
    D7("7 天", 7 * 86_400_000),
}

data class DiagFlags(
    val monitor: Boolean = false,
    val listener: Boolean = false,
    val postNotifications: Boolean = false,
    val exactAlarm: Boolean = false,
    val alarmActive: Boolean = false,
    val alarmInterval: Int = 15,
    val alarmNextAt: Long = 0,
    val lastCollect: Long = 0,
)

class DiagViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx get() = getApplication<Application>()
    private val store = DiagStore.get(app)

    private val _window = MutableStateFlow(DiagWindow.H12)
    val window: StateFlow<DiagWindow> = _window.asStateFlow()

    private val _events = MutableStateFlow<List<DiagEvent>>(emptyList())
    val events: StateFlow<List<DiagEvent>> = _events.asStateFlow()

    private val _apps = MutableStateFlow<List<AppSummary>>(emptyList())
    val apps: StateFlow<List<AppSummary>> = _apps.asStateFlow()

    private val _alarm = MutableStateFlow(AlarmSummary(0, null, null, 0))
    val alarm: StateFlow<AlarmSummary> = _alarm.asStateFlow()

    private val _flags = MutableStateFlow(DiagFlags())
    val flags: StateFlow<DiagFlags> = _flags.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        viewModelScope.launch {
            combine(store.version, _window) { _, w -> w }.collect { reload(it) }
        }
        refreshFlags()
    }

    private suspend fun reload(w: DiagWindow) {
        val since = System.currentTimeMillis() - w.ms
        val list = withContext(Dispatchers.IO) { store.load(since) }
        val pkgs = Prefs(ctx).allTargets()
        _events.value = list
        _apps.value = withContext(Dispatchers.Default) { Summary.apps(list, pkgs) }
        _alarm.value = Summary.alarm(list)
        refreshFlags()
    }

    fun setWindow(w: DiagWindow) { _window.value = w }

    fun refreshFlags() {
        _flags.value = DiagFlags(
            monitor = Monitor.isEnabled(ctx),
            listener = NotifyListener.isEnabled(ctx),
            postNotifications = ContextCompat.checkSelfPermission(
                ctx, android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED,
            exactAlarm = AlarmTest.canExact(ctx),
            alarmActive = AlarmTest.isActive(ctx),
            alarmInterval = AlarmTest.interval(ctx),
            alarmNextAt = AlarmTest.nextAt(ctx),
            lastCollect = store.lastCollect,
        )
    }

    fun captureNow() {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            val n = Collector.collect(ctx)
            _message.value = if (n < 0) "Shizuku 未就緒，無法擷取" else "已擷取，新增 $n 筆事件"
            _busy.value = false
            refreshFlags()
        }
    }

    fun setMonitor(on: Boolean) {
        Monitor.setEnabled(ctx, on)
        refreshFlags()
        if (on) captureNow()
    }

    /** 用 Shizuku 一次授予：通知監聽、發通知、精確鬧鐘 */
    fun grantAll() {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            val pkg = ctx.packageName
            val cmds = listOf(
                "cmd notification allow_listener ${NotifyListener.component(ctx).flattenToString()}",
                "pm grant $pkg android.permission.POST_NOTIFICATIONS",
                "appops set $pkg SCHEDULE_EXACT_ALARM allow",
            )
            val failed = cmds.map { ShizukuShell.exec(it) }.count { !it.ok }
            _message.value = if (failed == 0) "權限已授予" else "$failed 項授權失敗，可到系統設定手動開啟"
            _busy.value = false
            refreshFlags()
        }
    }

    fun startAlarm(minutes: Int) { AlarmTest.start(ctx, minutes); refreshFlags() }
    fun stopAlarm() { AlarmTest.stop(ctx); refreshFlags() }

    fun clear() = viewModelScope.launch(Dispatchers.IO) { store.clear() }

    fun consumeMessage() { _message.value = null }
}
