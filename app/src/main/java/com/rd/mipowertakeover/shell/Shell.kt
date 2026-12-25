package com.rd.mipowertakeover.shell

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 執行 shell 指令的唯一入口。
 * 預設用內建的無線偵錯連線 ([AdbShell])；若手機上的 Shizuku 已授權給本 App，就優先用它。
 */
object Shell {

    enum class State {
        /** 還沒做過一次性設定 */
        NEED_SETUP,
        /** 設定過，但目前連不上 */
        OFFLINE,
        CONNECTING,
        READY,
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    val state: StateFlow<State> by lazy {
        combine(ShizukuShell.state, AdbShell.state, ::merge)
            .stateIn(scope, SharingStarted.Eagerly, merge(ShizukuShell.state.value, AdbShell.state.value))
    }

    private fun merge(shizuku: ShizukuShell.State, adb: AdbShell.State) = when {
        shizuku == ShizukuShell.State.READY || adb == AdbShell.State.READY -> State.READY
        shizuku == ShizukuShell.State.CONNECTING || adb == AdbShell.State.CONNECTING -> State.CONNECTING
        adb == AdbShell.State.OFFLINE -> State.OFFLINE
        else -> State.NEED_SETUP
    }

    val viaShizuku get() = ShizukuShell.state.value == ShizukuShell.State.READY

    fun init(context: Context) {
        AdbShell.init(context)
        ShizukuShell.init()
    }

    fun refresh() {
        ShizukuShell.refresh()
        if (!viaShizuku) AdbShell.refresh()
    }

    /** 暫時用不到連線時呼叫 */
    fun release() = AdbShell.release()

    suspend fun awaitReady(timeoutMs: Long = 25_000): Boolean {
        if (state.value == State.READY) return true
        refresh()
        return withTimeoutOrNull(timeoutMs) { state.first { it == State.READY } } != null
    }

    suspend fun exec(cmd: String, timeoutMs: Long = 30_000): ShellResult =
        if (viaShizuku) ShizukuShell.exec(cmd, timeoutMs) else AdbShell.exec(cmd, timeoutMs)
}
