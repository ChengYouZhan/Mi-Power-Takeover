package com.rd.mipowertakeover.policy

/** 用 shell 安裝 APK，等同電腦上的 adb install */
object Install {

    /**
     * 直接給路徑時 system_server 讀不到 App 的資料夾，所以由 shell 讀檔再餵給 pm。
     * -r 保留資料更新、-t 允許 Android Studio 直接編譯出來的測試版。
     */
    fun command(path: String, size: Long, userId: Int): String {
        require(PATH.matches(path)) { "路徑含有不允許的字元：$path" }
        require(size > 0 && userId >= 0)
        return "cat '$path' | pm install -r -t --user $userId -S $size"
    }

    /** 把 pm 的錯誤碼換成看得懂的說明；沒有對應時回傳原文 */
    fun explain(output: String): String =
        REASONS.firstOrNull { it.first in output }?.second ?: output.trim().ifEmpty { "不明原因" }

    private val PATH = Regex("[A-Za-z0-9_./-]+")

    private val REASONS = listOf(
        "INSTALL_FAILED_USER_RESTRICTED" to
            "被系統擋下。請到「開發者選項」打開「USB 安裝」，若跳出確認視窗請按「繼續安裝」",
        "INSTALL_FAILED_UPDATE_INCOMPATIBLE" to
            "簽章和手機上的版本不同，不能直接覆蓋。要先解除安裝舊版，舊版的資料會消失",
        "INSTALL_FAILED_VERSION_DOWNGRADE" to "手機上的版本比較新，不能降版安裝",
        "INSTALL_FAILED_MISSING_SPLIT" to "這個 App 分成好幾個 APK，只裝其中一個無法使用",
        "INSTALL_FAILED_NO_MATCHING_ABIS" to "這個 APK 不支援這支手機的處理器",
        "INSTALL_FAILED_OLDER_SDK" to "這個 App 需要更新的 Android 版本",
        "INSTALL_FAILED_DEPRECATED_SDK_VERSION" to "這個 App 太舊，這個 Android 版本不允許安裝",
        "INSTALL_FAILED_INSUFFICIENT_STORAGE" to "儲存空間不足",
        "INSTALL_FAILED_VERIFICATION_FAILURE" to "被系統的安全檢查擋下",
        "INSTALL_PARSE_FAILED_NO_CERTIFICATES" to "這個 APK 沒有簽章",
    )
}
