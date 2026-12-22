package com.rd.mipowertakeover

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.rd.mipowertakeover.data.Prefs
import com.rd.mipowertakeover.diag.DiagEvent
import com.rd.mipowertakeover.diag.DiagStore
import com.rd.mipowertakeover.diag.EventType
import com.rd.mipowertakeover.policy.Launch
import com.rd.mipowertakeover.policy.PowerPolicy
import com.rd.mipowertakeover.shell.Shell
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/** 確保受保護的 App 真的在執行 */
object Keeper {

    /** 正在執行的套件；讀不到時回傳 null */
    suspend fun running(pkgs: Collection<String>): Set<String>? {
        val r = Shell.exec(Launch.PS)
        return if (r.ok) Launch.running(r.out, pkgs) else null
    }

    /** 打開小米的「自動啟動」，並記住原值供還原。非小米手機沒有這一項，直接略過。 */
    suspend fun allowAutostart(prefs: Prefs, pkgs: Collection<String>, log: (String) -> Unit): Int {
        var fail = 0
        for (p in pkgs) {
            val mode = Launch.autostartMode(Shell.exec(Launch.getAutostart(p)).out) ?: continue
            if (mode == "allow") continue
            if (p !in prefs.autostart) prefs.autostart += p to mode
            val r = Shell.exec(Launch.setAutostart(p, "allow"))
            if (!r.ok) fail++
            log(if (r.ok) "✓ $p：允許自動啟動" else "✗ $p：允許自動啟動\n   ${r.brief()}")
        }
        return fail
    }

    /** 只還原我們改過的 */
    suspend fun restoreAutostart(prefs: Prefs, pkgs: Collection<String>, log: (String) -> Unit) {
        for (p in pkgs) {
            val mode = prefs.autostart[p] ?: continue
            val r = Shell.exec(Launch.setAutostart(p, mode))
            if (r.ok) prefs.autostart -= p
            log("${if (r.ok) "✓" else "✗"} $p：自動啟動還原為 $mode")
        }
    }

    /** 啟動沒在執行的 App，不會跳出畫面。回傳最後仍沒有執行的。 */
    suspend fun wake(prefs: Prefs, pkgs: Collection<String>, log: (String) -> Unit): Set<String> {
        val dead = pkgs - (running(pkgs) ?: return emptySet())
        if (dead.isEmpty()) return emptySet()
        allowAutostart(prefs, dead, log)
        dead.forEach { Shell.exec(Launch.wake(it)) }
        delay(1_500)
        val still = dead.toSet() - running(dead).orEmpty()
        dead.forEach { log(if (it in still) "✗ $it：無法在背景啟動" else "✓ $it：已在背景啟動") }
        return still
    }

    /** 開機後排程一次。等到有 Wi-Fi 才執行，因為內建連線需要 Wi-Fi。 */
    fun scheduleAfterBoot(c: Context) {
        if (!Prefs(c).hasOriginalMillet) return // 目前沒有保護
        WorkManager.getInstance(c).enqueueUniqueWork(
            "after_boot",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<BootWorker>()
                .setInitialDelay(30, TimeUnit.SECONDS) // 讓會自己啟動的 App 先啟動
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .build(),
        )
    }
}

/** 重新開機後：重新套用設定，再把沒有自己啟動的 App 叫起來 */
class BootWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        val prefs = Prefs(c)
        if (!prefs.hasOriginalMillet) return Result.success()
        fun note(msg: String) =
            DiagStore.get(c).append(DiagEvent(System.currentTimeMillis(), EventType.INFO, msg = msg))

        try {
            if (!Shell.awaitReady()) {
                if (runAttemptCount < 5) return Result.retry()
                note("開機後自動啟動失敗：連不上")
                return Result.failure()
            }
            val targets = prefs.appliedTargets
            val failed = PowerPolicy.applySteps(targets, prefs.options, prefs.originalMillet)
                .count { !Shell.exec(it.cmd).ok }
            Keeper.allowAutostart(prefs, targets + PowerPolicy.SELF) {}
            val before = Keeper.running(targets).orEmpty()
            val still = Keeper.wake(prefs, targets) {}
            note(
                "開機後自動檢查：原本 ${before.size} 個在執行，啟動了 ${targets.size - before.size - still.size} 個" +
                    (if (still.isEmpty()) "" else "，啟動不了 ${still.joinToString()}") +
                    (if (failed == 0) "" else "，$failed 項設定失敗")
            )
            return Result.success()
        } finally {
            Shell.release()
        }
    }
}
