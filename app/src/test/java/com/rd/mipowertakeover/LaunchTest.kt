package com.rd.mipowertakeover

import com.rd.mipowertakeover.policy.Launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LaunchTest {

    @Test
    fun runningIgnoresClonesAndSimilarNames() {
        val ps = """
            USER           NAME
            u0_a528        jp.naver.line.android
            u0_a300        com.shopee.tw:push
            u999_a301      com.instagram.android
            u0_a302        com.pionex.client2
            system         com.android.settings
        """.trimIndent()
        val pkgs = listOf(
            "jp.naver.line.android", "com.shopee.tw", "com.instagram.android",
            "com.pionex.client", "com.android.settings",
        )
        assertEquals(
            setOf("jp.naver.line.android", "com.shopee.tw", "com.android.settings"),
            Launch.running(ps, pkgs),
        )
    }

    @Test
    fun autostartMode() {
        assertEquals("ignore", Launch.autostartMode("MIUIOP(10008): ignore; rejectTime=+13m7s181ms ago\n"))
        assertEquals("allow", Launch.autostartMode("MIUIOP(10008): allow; time=+3d ago"))
        assertNull(Launch.autostartMode("Error: Unknown operation string: 10008"))
        assertNull(Launch.autostartMode("No operations."))
    }

    @Test
    fun rejectsInjection() {
        assertThrows(IllegalArgumentException::class.java) { Launch.wake("a.b; reboot") }
        assertThrows(IllegalArgumentException::class.java) { Launch.setAutostart("a.b", "allow; reboot") }
    }
}
