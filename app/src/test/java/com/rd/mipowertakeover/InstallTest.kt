package com.rd.mipowertakeover

import com.rd.mipowertakeover.policy.Install
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallTest {

    @Test
    fun command() {
        assertEquals(
            "cat '/storage/emulated/0/a.b/install.apk' | pm install -r -t --user 0 -S 12",
            Install.command("/storage/emulated/0/a.b/install.apk", 12, 0),
        )
    }

    @Test
    fun rejectsInjection() {
        assertThrows(IllegalArgumentException::class.java) { Install.command("/a'; reboot; '", 1, 0) }
        assertThrows(IllegalArgumentException::class.java) { Install.command("/a.apk", 0, 0) }
    }

    @Test
    fun explain() {
        assertTrue("USB 安裝" in Install.explain("Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]"))
        assertEquals("Failure [SOMETHING_NEW]", Install.explain("Failure [SOMETHING_NEW]\n"))
        assertEquals("不明原因", Install.explain(" "))
    }
}
