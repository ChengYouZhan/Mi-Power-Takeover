# Mi Power Takeover

[![Build](https://github.com/ChengYouZhan/Mi-Power-Takeover/actions/workflows/build.yml/badge.svg)](https://github.com/ChengYouZhan/Mi-Power-Takeover/actions/workflows/build.yml)

讓指定的 App 不被小米 HyperOS 的省電機制凍結或殺掉，避免漏收 LINE、Instagram 等 App 的推播。不需要 root，也不需要安裝其他 App：它自己連上手機的「無線偵錯」取得 shell (adb) 權限。

它把原本要在 Termux 或電腦上手動輸入的 adb 指令做成 App：選好要保護的 App，按「開始保護」，隨時可以「停止保護」。「進階」裡有診斷頁，記錄這些 App 被凍結、被殺、收到推播的時間，讓你確認設定到底有沒有效。

> 測試環境：Xiaomi 14（HyperOS 3.0 / Android 16）。其他機型或版本的系統行為可能不同。

## 功能

### 保護
對每個勾選的 App 執行以下設定：

| 項目 | 指令 | 作用 |
|---|---|---|
| Greezer 免凍結清單 | `settings put system MILLET_NO_RESTRICT_APP ...` | 小米的凍結機制 (Greezer/Millet) 不凍結這個 App |
| Doze 白名單 | `dumpsys deviceidle whitelist +pkg` | 待機 (Doze) 時仍可使用網路和喚醒 |
| 背景執行權限 | `cmd appops set pkg RUN_IN_BACKGROUND / RUN_ANY_IN_BACKGROUND / WAKE_LOCK allow` | 允許背景執行與保持喚醒 |
| 自動啟動（小米） | `cmd appops set pkg 10008 allow` | 允許 App 開機後自己啟動、被推播叫醒 |
| 待機分組 | `am set-standby-bucket pkg active` | 系統不會限制它的排程工作和鬧鐘 |

另有全域選項（在「進階 → 設定」）：
- 關閉 Android 原生的 cached app freezer：`device_config put activity_manager_native_boot use_freezer false`。會一併鎖定 device_config 的同步設定，避免被線上設定蓋回。
- 關閉 phantom process killer
- 停用 PowerKeeper (`com.miui.powerkeeper`) 和 Joyose (`com.xiaomi.joyose`)。預設不開，副作用較大。

Google Play 服務、Google 服務架構、Play 商店以及本 App 本身，會自動加入清單而且不能取消勾選，因為 FCM 推播要靠它們。

第一次套用時會備份原本的 `MILLET_NO_RESTRICT_APP`，「停止保護」會把所有設定恢復成套用前的狀態。

### 診斷（在「進階」裡）
- **凍結與被殺紀錄**：從 Greezer 的 dump 和 logcat 的 `am_kill`、`am_proc_died` 記錄凍結、解凍、被殺的事件。
- **PID 變化**：PID 換了代表 App 曾被殺掉後重新啟動。
- **推播延遲**：透過通知存取權限，計算「訊息送出時間 → 通知跳出時間」的差距。只記錄延遲數字，不儲存通知內容。
- **排程測試**：每 10、15、30 或 60 分鐘設一個精確鬧鐘，記錄實際觸發時間比預定晚了多少，用來看系統是否延後喚醒。
- **背景紀錄**：用 WorkManager 每 15 分鐘自動擷取一次。
- **統計**：依時間範圍（1 小時、12 小時、24 小時、7 天）彙整每個 App 的凍結、被殺、推播次數和延遲。

### 安裝 APK（在「進階 → 設定」裡）
選手機裡的 APK，用 shell 的 `pm install` 安裝，和在電腦上執行 `adb install` 一樣。安裝前會顯示名稱、套件與版本。可以裝 Android Studio 直接編譯出來的測試版。不支援 `.apks`、`.xapk` 這類分割檔。

小米手機若顯示「被系統擋下」，要先到開發者選項打開「USB 安裝」。

## 能做到與做不到的

這個 App 拿到的是 shell (adb) 權限，所以 只能調整 **shell 改得到的設定**：系統設定值、Doze、appops、standby bucket、device_config，以及停用系統 App。

至於 system_server 和核心裡的小米機制（Greezer、Millet、SmartPower），shell 沒辦法改它們的程式行為。要完全接管這些機制，需要 root 搭配 LSPosed。實際上，把 App 放進 `MILLET_NO_RESTRICT_APP` 加上 Doze 白名單，就已經能讓 Greezer 不去凍結它。

收不到推播也不一定是手機的問題。如果 FCM 連線正常、App 也沒被凍結，可能是 App 自己的設定，例如 LINE 在電腦版登入時只通知電腦。可以用診斷頁和 `dumpsys activity service com.google.android.gms/.gcm.GcmService` 釐清是哪一段出問題。

## 使用方式

1. 安裝後打開 App，按「開始設定」，照畫面做一次就好：
   - 連上 Wi‑Fi，打開開發者選項。
   - 打開「USB 偵錯」和「USB 偵錯（安全設定）」（後者是小米特有，需要 SIM 卡和小米帳號）。
   - 打開「無線偵錯」（跳出詢問時勾選「一律允許」），點「使用配對碼配對裝置」，在本 App 的通知裡輸入 6 位數配對碼。
2. 選擇要保護的 App，按「開始保護」，再重新開機一次。

首頁會顯示每個 App 現在有沒有在執行。重新開機後，連上 Wi‑Fi 時 App 會自動重新套用設定，並在背景啟動還沒執行的 App（不會跳出畫面）；打開本 App 時也會檢查一次。

保護設定會留在系統裡，之後不用一直連線。打開 App 時它會檢查保護是否還在，失效的話按「重新套用」。移除 App 之前請先「停止保護」。

太久沒打開 App 時，系統可能自動撤銷配對，要修改設定時再配對一次即可，已套用的保護不受影響。

已經在用 [Shizuku](https://shizuku.rikka.app/) 的人，可以到「進階 → 設定」改用它。

### 安全性

- 配對後 App 等同擁有這支手機的 adb 權限。連線金鑰只存在 App 私有目錄，不會備份到雲端。
- App 只連到手機自己，不連外部伺服器。
- 無線偵錯只在需要時由 App 打開，離開後幾秒內關閉，原本就開著的也會一併關掉。
- 「進階」頁可以開關 USB 偵錯；本 App 用不到它，設定完可以關掉。

## 編譯

需要 JDK 17 以上（建議使用 Android Studio 內附的 JBR），以及 Android SDK 37。

```bash
./gradlew testDebugUnitTest   # 單元測試
./gradlew assembleDebug       # 產生 app/build/outputs/apk/debug/app-debug.apk
```

每次 push 到 `main` 時，GitHub Actions 會自動跑測試並編譯 debug APK，可在 Actions 頁面的 Artifacts 下載。

## 發布新版本

推送 `v主版號.次版號.修訂號` 格式的 tag，GitHub Actions 會編譯 release APK 並建立 [Release](https://github.com/ChengYouZhan/Mi-Power-Takeover/releases)：

```bash
git tag v0.2.0
git push origin v0.2.0
```

- 版本號取自 tag：`versionName` 為 `0.2.0`，`versionCode` 為 `主版號*10000 + 次版號*100 + 修訂號`（`200`）。
- 若有 `release-notes/<tag>.md`，會用它當 release note，否則由 GitHub 自動產生。
- tag 含 `-`（例如 `v0.2.0-beta.1`）會標為 pre-release。
- Release 用正式金鑰簽章，金鑰不在 repo 內，由 GitHub Secrets 的 `RELEASE_KEYSTORE_BASE64`（keystore 檔的 base64）和 `RELEASE_KEYSTORE_PASSWORD` 提供，alias 固定為 `mipowertakeover`。缺少任何一個，workflow 會停止發佈。
- Debug 版和 `v0.1.0-beta.1` 用專案內公開的 `keystore/debug.keystore` 簽章，和 Release 版簽章不同，不能互相覆蓋安裝，要先「還原」、解除安裝，再安裝。

## 技術架構

- Kotlin、Jetpack Compose (Material 3)，minSdk 30
- `shell/`：`Shell` 是執行指令的唯一入口。預設用 `AdbShell`（以 [libadb-android](https://github.com/MuntashirAkon/libadb-android)，Apache-2.0，連到本機 adbd），有授權 Shizuku 時改用 `ShizukuShell`
- `policy/PowerPolicy.kt`：產生套用與還原的指令清單，純函式，附單元測試
- `diag/`：資料收集 (Collector)、解析 (Parsers)、事件儲存 (JSONL)、通知監聽、精確鬧鐘測試、WorkManager 背景工作

## 免責聲明

這個 App 會修改系統設定並可以停用系統元件，可能增加耗電，也可能影響系統穩定性。使用前請了解每個選項的作用，風險自負。
