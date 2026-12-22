package com.rd.mipowertakeover.policy

import com.rd.mipowertakeover.BuildConfig

/** 使用者可開關的全域選項 */
data class PolicyOptions(
    /** 關閉 Android 原生 cached apps freezer（重開機後生效） */
    val disableNativeFreezer: Boolean = true,
    /** 關閉 phantom process killer（避免子程序被殺） */
    val disablePhantomKiller: Boolean = true,
    /** 停用 PowerKeeper（小米省電策略層，有副作用） */
    val disablePowerKeeper: Boolean = false,
    /** 停用 Joyose（小米雲端控制） */
    val disableJoyose: Boolean = false,
)

/** 一個要執行的步驟：給使用者看的說明 + 實際指令 */
data class Step(val label: String, val cmd: String)

/**
 * 產生「套用」與「還原」要執行的 shell 指令。
 * 這裡只有純函式，不碰 Android API，方便做單元測試。
 */
object PowerPolicy {

    const val MILLET_KEY = "MILLET_NO_RESTRICT_APP"
    const val POWERKEEPER = "com.miui.powerkeeper"
    const val JOYOSE = "com.xiaomi.joyose"

    const val SELF = BuildConfig.APPLICATION_ID

    /**
     * 永遠加入白名單的必要套件：FCM 推播依賴的 Google 核心套件，
     * 以及本 App 自己（背景診斷與排程測試需要不被凍結）
     */
    val CORE_PACKAGES = listOf(
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.vending",
        SELF,
    )

    /** 第一次啟動時預設勾選的常用通訊與購物 App（若有安裝） */
    val DEFAULT_TARGETS = listOf(
        "jp.naver.line.android",
        "com.facebook.orca",
        "com.whatsapp",
        "org.telegram.messenger",
        "com.tencent.mm",
        "com.discord",
        "com.instagram.android",
        "com.shopee.tw",
    )

    private val APP_OPS = listOf("RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND", "WAKE_LOCK")

    private val PKG_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /** 套件名稱只允許合法字元，避免把奇怪字串拼進 shell 指令 */
    fun isValidPackage(pkg: String) = PKG_REGEX.matches(pkg)

    /** settings get 回傳的值轉成套件清單（"null" 或空字串視為空） */
    fun parseMillet(value: String?): List<String> {
        val v = value?.trim().orEmpty()
        if (v.isEmpty() || v == "null") return emptyList()
        return v.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** 合併原有清單（保留系統或其他工具加的）與我們的目標，去除重複並保持順序 */
    fun mergeMillet(original: String?, targets: Collection<String>): String =
        (parseMillet(original) + CORE_PACKAGES + targets).distinct().joinToString(",")

    private fun checked(targets: Collection<String>): List<String> {
        val bad = targets.filterNot(::isValidPackage)
        require(bad.isEmpty()) { "不合法的套件名稱：$bad" }
        return (CORE_PACKAGES + targets).distinct()
    }

    /**
     * 套用保活策略。
     * @param originalMillet 第一次套用前保存的 [MILLET_KEY] 原始值，以它為基底合併，
     *   這樣取消勾選的 App 會從清單移除，而原本就有的項目會保留
     * @param released 之前套用過、這次已取消勾選的套件，會把它們的設定還原
     */
    fun applySteps(
        targets: Collection<String>,
        options: PolicyOptions,
        originalMillet: String?,
        released: Collection<String> = emptyList(),
    ): List<Step> {
        val pkgs = checked(targets)
        val steps = mutableListOf<Step>()

        steps += Step(
            "Greezer 免凍結清單",
            "settings put system $MILLET_KEY '${mergeMillet(originalMillet, targets)}'",
        )
        steps += releaseSteps(released.filterNot { it in pkgs })

        for (p in pkgs) {
            steps += Step("$p：加入 Doze 白名單", "dumpsys deviceidle whitelist +$p")
            steps += Step(
                "$p：允許背景執行",
                APP_OPS.joinToString(" && ") { "cmd appops set $p $it allow" },
            )
            steps += Step("$p：待機分組設為 active", "am set-standby-bucket $p active")
        }

        if (options.disableNativeFreezer || options.disablePhantomKiller) {
            // 不鎖住的話，device_config 會被 Google 伺服器同步蓋回去
            steps += Step(
                "鎖定 device_config（防止雲端同步覆蓋）",
                "device_config set_sync_disabled_for_tests persistent",
            )
        }
        if (options.disableNativeFreezer) {
            steps += Step(
                "關閉原生 freezer（重開機後生效）",
                "device_config put activity_manager_native_boot use_freezer false",
            )
        }
        if (options.disablePhantomKiller) {
            steps += Step(
                "關閉 phantom process killer",
                "settings put global settings_enable_monitor_phantom_procs false",
            )
        }
        if (options.disablePowerKeeper) {
            steps += Step("停用 PowerKeeper", "pm disable-user --user 0 $POWERKEEPER")
        }
        if (options.disableJoyose) {
            steps += Step("停用 Joyose", "pm disable-user --user 0 $JOYOSE")
        }
        return steps
    }

    /**
     * 還原成套用前的狀態。
     * @param originalMillet 第一次套用前保存的原始值；null 代表原本沒有這個設定
     */
    fun restoreSteps(targets: Collection<String>, originalMillet: String?): List<Step> {
        val pkgs = checked(targets)
        val steps = mutableListOf<Step>()

        steps += if (parseMillet(originalMillet).isEmpty()) {
            Step("移除 Greezer 免凍結清單", "settings delete system $MILLET_KEY")
        } else {
            Step("還原 Greezer 免凍結清單", "settings put system $MILLET_KEY '${originalMillet!!.trim()}'")
        }

        steps += releaseSteps(pkgs)
        steps += Step("恢復原生 freezer 預設", "device_config delete activity_manager_native_boot use_freezer")
        steps += Step("解除 device_config 鎖定", "device_config set_sync_disabled_for_tests none")
        steps += Step("恢復 phantom process killer", "settings delete global settings_enable_monitor_phantom_procs")
        steps += Step("啟用 PowerKeeper", "pm enable $POWERKEEPER")
        steps += Step("啟用 Joyose", "pm enable $JOYOSE")
        return steps
    }

    /** 撤銷單一 App 的保活設定（standby bucket 不需還原，系統會自動重新分組） */
    fun releaseSteps(pkgs: Collection<String>): List<Step> {
        val bad = pkgs.filterNot(::isValidPackage)
        require(bad.isEmpty()) { "不合法的套件名稱：$bad" }
        return pkgs.distinct().flatMap { p ->
            listOf(
                // Google 核心套件可能原本就在系統白名單，移除失敗是正常的
                Step("$p：移出 Doze 白名單", "dumpsys deviceidle whitelist -$p"),
                Step(
                    "$p：背景權限還原為預設",
                    APP_OPS.joinToString(" && ") { "cmd appops set $p $it default" },
                ),
            )
        }
    }

    /** am get-standby-bucket 的數字轉成文字 */
    fun bucketName(raw: String): String = when (raw.trim()) {
        "5" -> "exempted"
        "10" -> "active"
        "20" -> "working_set"
        "30" -> "frequent"
        "40" -> "rare"
        "45" -> "restricted"
        "50" -> "never"
        else -> raw.trim().ifEmpty { "?" }
    }

    /** 判斷 `dumpsys deviceidle whitelist` 的輸出是否包含某套件（格式：type,pkg,uid） */
    fun inDozeWhitelist(dump: String, pkg: String): Boolean =
        dump.lineSequence().any { line -> line.split(',').getOrNull(1)?.trim() == pkg }
}
