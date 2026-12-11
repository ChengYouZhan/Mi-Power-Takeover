package com.rd.mipowertakeover.diag

/**
 * 推播實驗：結束 App 的背景程序，讓它自己的連線斷掉，只剩 FCM 能叫醒它，
 * 再請別人傳訊息，看 FCM 有沒有送到、App 有沒有跳通知。
 */
object Experiment {

    enum class Outcome(val title: String, val bad: Boolean) {
        WAITING("等待中", false),
        FCM_OK("FCM 路線正常", false),
        FCM_NO_NOTIFY("FCM 有送到，但沒跳通知", true),
        FCM_BLOCKED("FCM 送不進 App", true),
        RESTARTED("App 被自動重啟，實驗無效", false),
        NO_FCM("沒收到 FCM 推播", true),
    }

    data class Result(val outcome: Outcome, val detail: String, val events: List<DiagEvent>)

    /** 開始後超過這段時間還沒有任何推播或通知，才判定「沒收到 FCM」 */
    const val NO_PUSH_AFTER_MS = 3 * 60_000L

    /**
     * @param events 實驗開始後的事件（已依時間排序或未排序皆可）
     */
    fun evaluate(pkg: String, start: Long, now: Long, events: List<DiagEvent>): Result {
        val mine = events.filter { it.pkg == pkg && it.time >= start }.sortedBy { it.time }
        val pushes = mine.filter { it.type == EventType.PUSH }
        val notifies = mine.filter { it.type == EventType.NOTIFY && it.data?.optBoolean("opened") != true }
        val starts = mine.filter { it.type == EventType.START && it.data?.optBoolean("main") != false }
        val firstPush = pushes.firstOrNull()

        if (firstPush != null) {
            val failed = pushes.firstOrNull { it.data?.optString("result") in setOf("STOPPED", "FAILED") }
            if (failed != null) {
                return Result(
                    Outcome.FCM_BLOCKED,
                    "Google Play 服務收到推播，但交給 App 時失敗（${failed.msg}）。" +
                        "App 可能被設成「停止」狀態，請確認不是用強制停止結束它。",
                    mine,
                )
            }
            val after = notifies.firstOrNull { it.time >= firstPush.time }
            return if (after != null) {
                Result(
                    Outcome.FCM_OK,
                    "App 沒在跑時，伺服器有用 FCM 叫醒它（${Parsers.duration(after.time - firstPush.time)}後跳出通知）。" +
                        "推播機制本身沒問題，平常收不到是 App 活著時自己的連線出問題。",
                    mine,
                )
            } else {
                Result(
                    Outcome.FCM_NO_NOTIFY,
                    "FCM 推播已送到 App，但 App 沒有跳出通知。可能是 App 被叫醒後連不上伺服器拉訊息，或 App 內關閉了提醒。",
                    mine,
                )
            }
        }

        val selfStart = starts.firstOrNull { it.data?.optBoolean("push") != true }
        if (selfStart != null) {
            return Result(
                Outcome.RESTARTED,
                "還沒收到推播前，App 就因為「${selfStart.msg.substringAfter('：')}」重新啟動並建立自己的連線，" +
                    "無法分辨訊息走哪條路。請等它再閒置一陣子後重新實驗。",
                mine,
            )
        }

        if (now - start >= NO_PUSH_AFTER_MS && notifies.isEmpty()) {
            return Result(
                Outcome.NO_FCM,
                "App 沒在跑，FCM 也沒收到任何給它的推播。如果確定已經有人傳訊息超過 1 分鐘，" +
                    "代表伺服器沒有發 FCM：App 的推播註冊可能已失效，可試著在 App 內把提醒關掉再打開，或重新安裝。",
                mine,
            )
        }

        if (notifies.isNotEmpty()) {
            return Result(
                Outcome.WAITING,
                "有通知但沒看到 FCM 紀錄，請再按一次「查看結果」重新擷取。",
                mine,
            )
        }
        return Result(Outcome.WAITING, "還沒收到推播或通知。請確認已有人傳訊息，1～2 分鐘後再按「查看結果」。", mine)
    }
}
