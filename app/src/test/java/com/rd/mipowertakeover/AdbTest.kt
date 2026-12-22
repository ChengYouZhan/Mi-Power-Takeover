package com.rd.mipowertakeover

import com.rd.mipowertakeover.shell.AdbKey
import com.rd.mipowertakeover.shell.ShellV2
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.nio.file.Files
import java.security.Signature

class AdbTest {

    @Test
    fun certificateMatchesKeyAndSurvivesReload() {
        val dir = Files.createTempDirectory("adbkey").toFile()
        try {
            val k = AdbKey.loadOrCreate(dir)
            k.certificate.verify(k.certificate.publicKey)
            k.certificate.checkValidity()
            val data = "x".toByteArray()
            val sig = Signature.getInstance("SHA256withRSA").run { initSign(k.privateKey); update(data); sign() }
            assert(Signature.getInstance("SHA256withRSA").run { initVerify(k.certificate); update(data); verify(sig) })
            assertArrayEquals(k.certificate.encoded, AdbKey.loadOrCreate(dir).certificate.encoded)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun packet(id: Int, body: ByteArray) =
        byteArrayOf(id.toByte(), body.size.toByte(), 0, 0, 0) + body

    @Test
    fun shellV2SeparatesStreamsAndExitCode() {
        val zh = "中文".toByteArray()
        // 中文字被切在兩個封包之間也要能正確還原
        val bytes = packet(1, zh.copyOfRange(0, 2)) + packet(2, "bad".toByteArray()) +
            packet(1, zh.copyOfRange(2, zh.size)) + packet(3, byteArrayOf(255.toByte()))
        val r = ShellV2.read(ByteArrayInputStream(bytes))
        assertEquals("中文", r.out)
        assertEquals("bad", r.err)
        assertEquals(255, r.code)
    }

    @Test
    fun shellV2FailsWhenConnectionDropsBeforeExit() {
        assertThrows(EOFException::class.java) {
            ShellV2.read(ByteArrayInputStream(packet(1, "partial".toByteArray())))
        }
    }
}
