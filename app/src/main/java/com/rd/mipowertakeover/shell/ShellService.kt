package com.rd.mipowertakeover.shell

import android.os.Bundle
import android.os.Process
import com.rd.mipowertakeover.IShellService
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * 由 Shizuku 在獨立程序中啟動（shell 或 root 身分），不是在 App 程序裡。
 * 必須保留無參數建構子，Shizuku 以反射建立它。
 */
class ShellService() : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun uid(): Int = Process.myUid()

    override fun exec(cmd: String): Bundle {
        val result = Bundle()
        try {
            val proc = ProcessBuilder("sh", "-c", cmd).start()
            proc.outputStream.close()

            // stdout / stderr 分開讀，避免緩衝區塞滿造成死結
            val out = StringBuilder()
            val err = StringBuilder()
            val tOut = thread { out.append(proc.inputStream.bufferedReader().readText()) }
            val tErr = thread { err.append(proc.errorStream.bufferedReader().readText()) }

            val finished = proc.waitFor(TIMEOUT_SEC, TimeUnit.SECONDS)
            if (!finished) proc.destroyForcibly()
            tOut.join(1000)
            tErr.join(1000)

            result.putInt(KEY_CODE, if (finished) proc.exitValue() else CODE_TIMEOUT)
            result.putString(KEY_OUT, out.toString().clip())
            result.putString(KEY_ERR, (if (finished) err.toString() else "timeout after ${TIMEOUT_SEC}s").clip())
        } catch (t: Throwable) {
            result.putInt(KEY_CODE, CODE_EXCEPTION)
            result.putString(KEY_OUT, "")
            result.putString(KEY_ERR, t.toString())
        }
        return result
    }

    // Binder 單次傳輸上限約 1MB，輸出過長就截斷
    private fun String.clip(): String =
        if (length <= MAX_CHARS) this else take(MAX_CHARS) + "\n…(truncated)"

    companion object {
        const val KEY_CODE = "code"
        const val KEY_OUT = "out"
        const val KEY_ERR = "err"
        const val CODE_TIMEOUT = -2
        const val CODE_EXCEPTION = -1
        private const val TIMEOUT_SEC = 30L
        private const val MAX_CHARS = 200_000
    }
}
