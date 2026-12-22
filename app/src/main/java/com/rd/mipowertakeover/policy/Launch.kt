package com.rd.mipowertakeover.policy

/** 檢查與啟動 App 用的指令和解析，純函式 */
object Launch {

    /** 小米「自動啟動」的 appop 編號；其他品牌沒有這一項 */
    private const val AUTOSTART_OP = 10008

    const val PS = "ps -A -o USER,NAME"

    /**
     * 從 [PS] 的輸出找出正在執行的套件。子程序（pkg:xxx）也算。
     * 只看主要使用者 (u0)，否則「應用雙開」的分身會被誤認成本尊。
     */
    fun running(ps: String, pkgs: Collection<String>): Set<String> {
        val alive = ps.lineSequence()
            .map { it.trim().split(Regex("\\s+")) }
            .filter { it.size == 2 && !(it[0].matches(Regex("u\\d+_.*")) && !it[0].startsWith("u0_")) }
            .map { it[1].substringBefore(':') }
            .toSet()
        return pkgs.filter { it in alive }.toSet()
    }

    /**
     * 不開畫面就啟動 App 的程序，並解除 stopped 狀態（stopped 的 App 連 FCM 推播都收不到）。
     * 利用 androidx 函式庫內含、只接受 shell 呼叫的兩個診斷用 receiver，大多數 App 至少有一個：
     * - ProfileInstallReceiver 的 SKIP_FILE：只寫一個「不必安裝 profile」的標記
     * - WorkManager 的 REQUEST_DIAGNOSTICS：只把排程狀態印到 logcat
     * App 沒有該 receiver 時，指令不會有任何作用。
     */
    fun wake(pkg: String): String {
        require(PowerPolicy.isValidPackage(pkg)) { "不合法的套件名稱：$pkg" }
        return listOf(
            "androidx.profileinstaller.action.SKIP_FILE" to "androidx.profileinstaller.ProfileInstallReceiver",
            "androidx.work.diagnostics.REQUEST_DIAGNOSTICS" to "androidx.work.impl.diagnostics.DiagnosticsReceiver",
        ).joinToString("; ") { (action, receiver) ->
            "am broadcast --user 0 --include-stopped-packages -a $action -n $pkg/$receiver"
        }
    }

    fun getAutostart(pkg: String): String {
        require(PowerPolicy.isValidPackage(pkg)) { "不合法的套件名稱：$pkg" }
        return "cmd appops get $pkg $AUTOSTART_OP"
    }

    fun setAutostart(pkg: String, mode: String): String {
        require(PowerPolicy.isValidPackage(pkg)) { "不合法的套件名稱：$pkg" }
        require(mode in MODES) { "不合法的模式：$mode" }
        return "cmd appops set $pkg $AUTOSTART_OP $mode"
    }

    private val MODES = setOf("allow", "ignore", "deny", "default", "foreground")

    /** 「MIUIOP(10008): ignore; rejectTime=…」→ ignore；不是小米或讀不到時回傳 null */
    fun autostartMode(out: String): String? = out.lineSequence()
        .firstOrNull { it.trim().startsWith("MIUIOP($AUTOSTART_OP)") }
        ?.substringAfter(':')?.substringBefore(';')?.trim()
        ?.takeIf { it in MODES }
}
