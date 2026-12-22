package com.rd.mipowertakeover.shell

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream

/** 解析 adb「shell,v2」的輸出：每包是 1 byte 類型 + 4 bytes little-endian 長度 + 內容 */
object ShellV2 {
    private const val STDOUT = 1
    private const val STDERR = 2
    private const val EXIT = 3
    private const val MAX_PACKET = 16 * 1024 * 1024

    /** 讀到結束碼為止；連線提早中斷會丟出例外 */
    fun read(input: InputStream): ShellResult {
        val data = DataInputStream(input)
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        while (true) {
            val id = data.readUnsignedByte()
            val len = Integer.reverseBytes(data.readInt())
            require(len in 0..MAX_PACKET) { "shell 封包長度不合理：$len" }
            val body = ByteArray(len).also(data::readFully)
            when (id) {
                STDOUT -> out.write(body)
                STDERR -> err.write(body)
                EXIT -> return ShellResult(
                    body.firstOrNull()?.toInt()?.and(0xFF) ?: -1,
                    out.toString("UTF-8"),
                    err.toString("UTF-8"),
                )
            }
        }
    }
}
