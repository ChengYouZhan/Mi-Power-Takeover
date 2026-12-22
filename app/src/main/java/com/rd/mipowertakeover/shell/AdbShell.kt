package com.rd.mipowertakeover.shell

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.edit
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.AdbStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * App 自己連上手機的「無線偵錯」取得 shell 權限，不需要另外安裝 Shizuku。
 *
 * 第一次要用配對碼配對。之後 App 有 WRITE_SECURE_SETTINGS，可以在需要時自己打開無線偵錯，
 * 用完再關掉（只關自己打開的，使用者手動開的不動）。
 */
@SuppressLint("StaticFieldLeak") // 只存 applicationContext
object AdbShell {

    enum class State { UNPAIRED, OFFLINE, CONNECTING, READY }

    enum class Problem {
        NO_WIFI,
        /** 無線偵錯沒開，而且 App 沒辦法自己打開 */
        WIRELESS_DEBUGGING_OFF,
        FAILED,
    }

    private const val TAG = "AdbShell"
    private const val ADB_WIFI = "adb_wifi_enabled"
    private const val DISCOVER_MS = 12_000L
    private const val EXEC_TIMEOUT_MS = 30_000L
    private const val IDLE_OFF_MS = 1_000L

    private lateinit var ctx: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val prefs by lazy { ctx.getSharedPreferences("adb", Context.MODE_PRIVATE) }

    private val _state = MutableStateFlow(State.UNPAIRED)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _problem = MutableStateFlow<Problem?>(null)
    val problem: StateFlow<Problem?> = _problem.asStateFlow()

    /** 已連線但權限不足：HyperOS 沒打開「USB 偵錯（安全設定）」 */
    private val _limited = MutableStateFlow(false)
    val limited: StateFlow<Boolean> = _limited.asStateFlow()

    @Volatile private var lastUse = 0L
    private val running = AtomicInteger()

    /** 畫面顯示中，不要因閒置而斷線 */
    @Volatile var visible = false
    private var idleJob: Job? = null

    private var paired: Boolean
        get() = prefs.getBoolean("paired", false)
        set(v) = prefs.edit { putBoolean("paired", v) }

    /** 離開時要不要由本 App 關掉無線偵錯；存起來，程序中途被殺後下次仍會記得關 */
    private var enabledByUs: Boolean
        get() = prefs.getBoolean("enabled_by_us", false)
        set(v) = prefs.edit { putBoolean("enabled_by_us", v) }

    private val manager by lazy {
        val key = AdbKey.loadOrCreate(ctx.noBackupFilesDir)
        object : AbsAdbConnectionManager() {
            override fun getPrivateKey(): PrivateKey = key.privateKey
            override fun getCertificate(): Certificate = key.certificate
            override fun getDeviceName() = "MiPowerTakeover"
        }.apply {
            setApi(Build.VERSION.SDK_INT)
            setTimeout(10, TimeUnit.SECONDS)
        }
    }

    fun init(context: Context) {
        ctx = context.applicationContext
        _state.value = if (paired) State.OFFLINE else State.UNPAIRED
    }

    // ---------- 連線 ----------

    /** 已配對時，在背景嘗試連線 */
    fun refresh() {
        idleJob?.cancel()
        if (paired) scope.launch { connect() }
    }

    suspend fun connect(): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!paired) return@withLock false
            if (manager.isConnected) {
                _state.value = State.READY
                if (_limited.value) unlockSelf()
                return@withLock true
            }
            _state.value = State.CONNECTING
            _problem.value = null
            try {
                if (!onWifi()) return@withLock offline(Problem.NO_WIFI)
                if (!enableWirelessDebugging()) return@withLock offline(Problem.WIRELESS_DEBUGGING_OFF)
                manager.connectTls(ctx, DISCOVER_MS)
                if (!manager.isConnected) return@withLock offline(Problem.FAILED)
                lastUse = SystemClock.elapsedRealtime()
                unlockSelf()
                _state.value = State.READY
                true
            } catch (e: AdbPairingRequiredException) {
                // 使用者撤銷授權，或太久沒用被系統自動撤銷
                Log.w(TAG, "pairing revoked", e)
                paired = false
                // 接著要去系統設定重新配對，離開 App 時不能關；配對成功後再接手
                enabledByUs = false
                openedForPairing = true
                _state.value = State.UNPAIRED
                false
            } catch (t: Throwable) {
                Log.w(TAG, "connect failed", t)
                offline(if (wirelessDebuggingOn() == false) Problem.WIRELESS_DEBUGGING_OFF else Problem.FAILED)
            }
        }
    }

    private fun offline(p: Problem): Boolean {
        _problem.value = p
        _state.value = State.OFFLINE
        return false
    }

    @Volatile private var openedForPairing = false

    /** 開始配對前呼叫：若無線偵錯原本是關的，配對成功後就由 App 負責關回去 */
    fun beginPairing() {
        if (wirelessDebuggingOn() == false) openedForPairing = true
    }

    /** 用配對碼配對並連線。失敗時回傳錯誤，成功回傳 null。 */
    suspend fun pair(host: String, port: Int, code: String): Throwable? = withContext(Dispatchers.IO) {
        try {
            manager.pair(host, port, code)
            paired = true
            if (openedForPairing) {
                enabledByUs = true
                openedForPairing = false
            }
            connect()
            null
        } catch (t: Throwable) {
            Log.w(TAG, "pair failed", t)
            t
        }
    }

    /**
     * 畫面離開後呼叫：關掉自己打開的無線偵錯並斷線。
     * 沒有指令在跑就當場關，不能延後：HyperOS 在關螢幕時會立刻凍結 App，切到桌面也只剩幾秒。
     */
    fun release() {
        idleJob?.cancel()
        if (visible) return
        if (closeIfIdle()) return
        idleJob = scope.launch {
            // 指令之間有短暫空檔，要連續閒置一段時間才算做完
            while (SystemClock.elapsedRealtime() - lastUse < IDLE_OFF_MS || !closeIfIdle()) delay(200)
        }
    }

    /** @return false = 還在忙，稍後再試 */
    private fun closeIfIdle(): Boolean {
        if (running.get() > 0 || !lock.tryLock()) return false
        try {
            if (!enabledByUs) return true
            runCatching { Settings.Global.putInt(ctx.contentResolver, ADB_WIFI, 0) }
            enabledByUs = false
            if (_state.value == State.READY) _state.value = State.OFFLINE
        } finally {
            lock.unlock()
        }
        // 關閉 socket 屬於網路操作，不能在主執行緒做
        scope.launch { lock.withLock { if (!visible) runCatching { manager.disconnect() } } }
        return true
    }

    // ---------- 執行 ----------

    suspend fun exec(cmd: String): ShellResult = withContext(Dispatchers.IO) {
        if (!manager.isConnected && !connect()) return@withContext ShellResult(-1, "", "尚未連線")
        running.incrementAndGet()
        try {
            run(cmd).also { if (!manager.isConnected) _state.value = State.OFFLINE }
        } finally {
            lastUse = SystemClock.elapsedRealtime()
            running.decrementAndGet()
        }
    }

    private suspend fun run(cmd: String): ShellResult {
        var timedOut = false
        return try {
            manager.openStream("shell,v2,raw:$cmd").use { stream ->
                // 讀取是阻塞的，逾時就關掉 stream 讓它跳出
                val watchdog = scope.launch {
                    delay(EXEC_TIMEOUT_MS)
                    timedOut = true
                    runCatching { stream.close() }
                }
                try {
                    ShellV2.read(input(stream))
                } finally {
                    watchdog.cancel()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "exec failed: $cmd", t)
            ShellResult(-1, "", if (timedOut) "執行逾時" else t.toString())
        }
    }

    /**
     * 不用函式庫的 openInputStream()：對方一關閉串流，它就回報結束，
     * 即使緩衝區還有沒讀完的資料，短指令因此偶爾會拿不到結果。直接讀 stream 沒有這個問題。
     */
    private fun input(stream: AdbStream) = object : InputStream() {
        override fun read(b: ByteArray, off: Int, len: Int) = stream.read(b, off, len)
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
        }
    }

    // ---------- 權限與系統設定 ----------

    /** 授予自己 WRITE_SECURE_SETTINGS，之後才能自動打開無線偵錯；失敗代表小米擋住了 shell */
    private suspend fun unlockSelf() {
        if (canWriteSecure()) { _limited.value = false; return }
        val r = run("pm grant ${ctx.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}")
        _limited.value = !r.ok
    }

    private fun canWriteSecure() =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** 讀不到時回傳 null */
    private fun wirelessDebuggingOn(): Boolean? =
        runCatching { Settings.Global.getInt(ctx.contentResolver, ADB_WIFI, 0) == 1 }.getOrNull()

    /** USB 偵錯和無線偵錯是各自獨立的開關；本 App 用不到它，只提供手動切換 */
    fun usbDebuggingOn(): Boolean =
        runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1 }
            .getOrDefault(false)

    /**
     * 切換 USB 偵錯會讓系統停掉 adbd，連無線偵錯也一起斷，而且不會自己恢復。
     * 所以先關無線偵錯，切換後再重新打開並連線。
     * @return false = 沒有權限（還沒配對過）
     */
    suspend fun setUsbDebugging(on: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!canWriteSecure()) return@withContext false
        val ok = lock.withLock {
            runCatching {
                manager.disconnect()
                if (paired) {
                    _state.value = State.CONNECTING
                    Settings.Global.putInt(ctx.contentResolver, ADB_WIFI, 0)
                    delay(500)
                }
                Settings.Global.putInt(ctx.contentResolver, Settings.Global.ADB_ENABLED, if (on) 1 else 0)
            }.getOrDefault(false).also { delay(1_500) } // 等 adbd 停好或啟動好
        }
        if (visible) connect() else if (paired) _state.value = State.OFFLINE
        ok
    }

    private fun enableWirelessDebugging(): Boolean {
        if (wirelessDebuggingOn() != false) { // 已開，或讀不到就直接試著連
            // 使用者開著本 App 時，就算是他自己打開的，離開時也一併關掉；背景工作則不動它
            if (visible && canWriteSecure()) enabledByUs = true
            return true
        }
        if (!canWriteSecure()) return false
        return runCatching {
            Settings.Global.putInt(ctx.contentResolver, ADB_WIFI, 1)
            enabledByUs = true
        }.isSuccess
    }

    fun onWifi(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        // 開著 VPN 或 Wi-Fi 沒有網路時，activeNetwork 不一定是 Wi-Fi，所以檢查全部
        @Suppress("DEPRECATION")
        return cm.allNetworks.any {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }
}
