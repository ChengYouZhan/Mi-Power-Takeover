package com.rd.mipowertakeover

import com.rd.mipowertakeover.policy.PolicyOptions
import com.rd.mipowertakeover.policy.PowerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerPolicyTest {

    private val line = "jp.naver.line.android"
    private val ig = "com.instagram.android"

    @Test
    fun packageValidation() {
        assertTrue(PowerPolicy.isValidPackage(line))
        assertFalse(PowerPolicy.isValidPackage("noDot"))
        assertFalse(PowerPolicy.isValidPackage("a.b; reboot"))
        assertFalse(PowerPolicy.isValidPackage("a.b'"))
        assertFalse(PowerPolicy.isValidPackage(""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInjection() {
        PowerPolicy.applySteps(listOf("a.b && reboot"), PolicyOptions(), null)
    }

    @Test
    fun milletParsing() {
        assertEquals(emptyList<String>(), PowerPolicy.parseMillet(null))
        assertEquals(emptyList<String>(), PowerPolicy.parseMillet("null\n"))
        assertEquals(listOf("a.b", "c.d"), PowerPolicy.parseMillet(" a.b, c.d ,"))
    }

    @Test
    fun milletMergeKeepsOriginalAndDedupes() {
        val merged = PowerPolicy.mergeMillet("com.other.app,com.google.android.gms", listOf(line))
        val list = merged.split(',')
        assertEquals("com.other.app", list.first())
        assertEquals(list.distinct(), list)
        assertTrue(list.containsAll(PowerPolicy.CORE_PACKAGES + line))
    }

    @Test
    fun applyIncludesCoreAndTargets() {
        val cmds = PowerPolicy.applySteps(listOf(line), PolicyOptions(), null).map { it.cmd }
        for (p in PowerPolicy.CORE_PACKAGES + line) {
            assertTrue(cmds.contains("dumpsys deviceidle whitelist +$p"))
            assertTrue(cmds.contains("am set-standby-bucket $p active"))
        }
        // 預設選項：鎖定同步 + 關 freezer + 關 phantom，不碰 PowerKeeper/Joyose
        assertTrue(cmds.contains("device_config set_sync_disabled_for_tests persistent"))
        assertTrue(cmds.any { "use_freezer false" in it })
        assertFalse(cmds.any { PowerPolicy.POWERKEEPER in it })
        assertFalse(cmds.any { PowerPolicy.JOYOSE in it })
    }

    @Test
    fun applyWithoutDeviceConfigOptionsDoesNotLockSync() {
        val opts = PolicyOptions(disableNativeFreezer = false, disablePhantomKiller = false)
        val cmds = PowerPolicy.applySteps(listOf(line), opts, null).map { it.cmd }
        assertFalse(cmds.any { "set_sync_disabled_for_tests" in it })
    }

    @Test
    fun applyReleasesUncheckedApps() {
        val cmds = PowerPolicy.applySteps(listOf(line), PolicyOptions(), null, released = listOf(ig, line))
            .map { it.cmd }
        assertTrue(cmds.contains("dumpsys deviceidle whitelist -$ig"))
        // 仍在目標裡的不會被撤銷
        assertFalse(cmds.contains("dumpsys deviceidle whitelist -$line"))
        assertFalse(cmds.first().contains(ig))
    }

    @Test
    fun restoreUsesOriginalMillet() {
        val deleted = PowerPolicy.restoreSteps(listOf(line), "").first().cmd
        assertEquals("settings delete system MILLET_NO_RESTRICT_APP", deleted)

        val restored = PowerPolicy.restoreSteps(listOf(line), "com.other.app").first().cmd
        assertEquals("settings put system MILLET_NO_RESTRICT_APP 'com.other.app'", restored)
    }

    @Test
    fun restoreReenablesSystemComponents() {
        val cmds = PowerPolicy.restoreSteps(listOf(line), null).map { it.cmd }
        assertTrue(cmds.contains("pm enable ${PowerPolicy.POWERKEEPER}"))
        assertTrue(cmds.contains("device_config set_sync_disabled_for_tests none"))
        assertTrue(cmds.any { "cmd appops set $line RUN_ANY_IN_BACKGROUND default" in it })
    }

    @Test
    fun dozeWhitelistParsing() {
        val dump = "system-excidle,com.android.shell,2000\nuser,jp.naver.line.android,10234\n"
        assertTrue(PowerPolicy.inDozeWhitelist(dump, line))
        assertFalse(PowerPolicy.inDozeWhitelist(dump, "jp.naver.line"))
    }

    @Test
    fun bucketNames() {
        assertEquals("active", PowerPolicy.bucketName("10\n"))
        assertEquals("restricted", PowerPolicy.bucketName("45"))
        assertEquals("99", PowerPolicy.bucketName("99"))
    }
}
