package com.rd.mipowertakeover.shell

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import com.rd.mipowertakeover.BuildConfig
import com.rd.mipowertakeover.IShellService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

data class ShellResult(val code: Int, val out: String, val err: String) {
    val ok get() = code == 0
    /** 給紀錄用的簡短輸出 */
    fun brief(max: Int = 300): String {
        val s = (out.trim() + "\n" + err.trim()).trim()
        return if (s.length <= max) s else s.take(max) + "…"
    }
}

/**
 * 管理與 Shizuku 的連線：偵測 Shizuku 是否在執行、請求授權、綁定 [ShellService]。
 * 在 Application.onCreate 呼叫 [init] 一次。
 */
object ShizukuShell {

    enum class State {
        /** Shizuku 沒有在執行（未啟動或未安裝） */
        NOT_RUNNING,
        /** Shizuku 版本太舊（< v11） */
        UNSUPPORTED,
        /** 尚未授權給本 App */
        NEED_PERMISSION,
        /** 已授權，正在綁定 UserService */
        CONNECTING,
        /** 可以執行指令 */
        READY,
    }

    private const val TAG = "ShizukuShell"
    private const val REQUEST_CODE = 1001

    private val _state = MutableStateFlow(State.NOT_RUNNING)
    val state: StateFlow<State> = _state.asStateFlow()

    /** UserService 的 uid：2000 = shell，0 = root，-1 = 未連線 */
    private val _uid = MutableStateFlow(-1)
    val uid: StateFlow<Int> = _uid.asStateFlow()

    @Volatile
    private var service: IShellService? = null
    private var initialized = false

    private val serviceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) return
            val s = IShellService.Stub.asInterface(binder)
            service = s
            _uid.value = runCatching { s.uid() }.getOrDefault(-1)
            _state.value = State.READY
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            _uid.value = -1
            refresh()
        }
    }

    fun init() {
        if (initialized) return
        initialized = true
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener {
            service = null
            _uid.value = -1
            _state.value = State.NOT_RUNNING
        }
        Shizuku.addRequestPermissionResultListener { code, result ->
            if (code == REQUEST_CODE && result == PackageManager.PERMISSION_GRANTED) refresh()
            else if (code == REQUEST_CODE) _state.value = State.NEED_PERMISSION
        }
        refresh()
    }

    /** 重新檢查 Shizuku 狀態，必要時綁定服務 */
    fun refresh() {
        try {
            when {
                !Shizuku.pingBinder() -> _state.value = State.NOT_RUNNING
                Shizuku.isPreV11() -> _state.value = State.UNSUPPORTED
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                    _state.value = State.NEED_PERMISSION
                service?.asBinder()?.pingBinder() == true -> _state.value = State.READY
                // 已在綁定中就不要重複綁定（onResume 也會呼叫 refresh）
                _state.value == State.CONNECTING -> Unit
                else -> {
                    _state.value = State.CONNECTING
                    Shizuku.bindUserService(serviceArgs, connection)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "refresh failed", t)
            _state.value = State.NOT_RUNNING
        }
    }

    fun requestPermission() {
        if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
            Shizuku.requestPermission(REQUEST_CODE)
        }
    }

    /** 等待 Shizuku 就緒（背景 Worker 啟動時 binder 是非同步送達的） */
    suspend fun awaitReady(timeoutMs: Long = 20_000): Boolean {
        if (state.value == State.READY) return true
        refresh()
        return withTimeoutOrNull(timeoutMs) { state.first { it == State.READY } } != null
    }

    /** 執行一條指令。Shizuku 尚未就緒時最多等 5 秒，仍未就緒則回傳失敗結果。 */
    suspend fun exec(cmd: String, timeoutMs: Long): ShellResult = withContext(Dispatchers.IO) {
        val s = service ?: run {
            withTimeoutOrNull(5_000) { state.first { it == State.READY } }
            service
        } ?: return@withContext ShellResult(-1, "", "Shizuku 未就緒（${state.value}）")

        try {
            val b = s.exec(cmd, timeoutMs)
            ShellResult(
                b.getInt(ShellService.KEY_CODE, -1),
                b.getString(ShellService.KEY_OUT).orEmpty(),
                b.getString(ShellService.KEY_ERR).orEmpty(),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "exec failed: $cmd", t)
            ShellResult(-1, "", t.toString())
        }
    }
}
