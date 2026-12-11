package com.rd.mipowertakeover

import com.rd.mipowertakeover.diag.DiagEvent
import com.rd.mipowertakeover.diag.EventType
import com.rd.mipowertakeover.diag.Parsers
import com.rd.mipowertakeover.diag.Summary
import com.rd.mipowertakeover.diag.AppSnap
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** 樣本取自小米 14（HyperOS 3.0 / Android 16）實機輸出 */
class DiagParsersTest {

    private val utc = ZoneId.of("UTC")

    private val greezer = """
        Settings:
          enable=true (persist.sys.powmillet.enable)
        Frozen processes:[7488, 9161, 14816]
        Greezer History :
        2026-12-11T15:53:48.835796 - LM FZ [10571] uid = [ 10119 10391 10528 ]
        2026-12-11T15:53:50.536435 - THAW uid = 10271 pid = [ 6499 ]  reason : provider caller : 1000
        2026-12-11T15:53:51.042641 - FZ uid = 10271 pid = [ 6499 ] reason : repeat caller : 8
        2026-12-11T15:53:51.655790 - LM timeout THAW uid = [ 10119 10391 ]
        2026-12-11T15:54:00.618302 - FZ uid = 10325 pid = [ 14816 9161 ]  reason : from module 16 caller : 1
        cloud power:[com.hp.printercontrol]
        ******** freezing record ********
          pkg: jp.naver.line.android           uid: 10528  frozenTime:     0  activeTime:   246  count:     0  thawReason: {}  rate: 0.00
          pkg: com.rd.mipowertakeover          uid: 10575  frozenTime:   251  activeTime:   259  count:     4  thawReason: {Activity Start/1, Activity Resume/1, adj/2}  rate: 0.97
    """.trimIndent()

    @Test
    fun uidMap() {
        val m = Parsers.uidMap("package:com.pionex.client uid:10299,99910299\npackage:jp.naver.line.android uid:10528\n")
        assertEquals(10299, m["com.pionex.client"])
        assertEquals(10528, m["jp.naver.line.android"])
    }

    @Test
    fun pids() {
        assertEquals(listOf(5939, 7391), Parsers.pids("5939 7391\n"))
        assertEquals(emptyList<Int>(), Parsers.pids(""))
    }

    @Test
    fun frozenPids() {
        assertEquals(setOf(7488, 9161, 14816), Parsers.frozenPids(greezer))
    }

    @Test
    fun greezerHistory() {
        val h = Parsers.greezerHistory(greezer, utc)
        assertEquals(5, h.size)

        // LM FZ：方括號裡的 10571 是被啟動的 App，被凍結的是 uid = [...] 清單
        assertTrue(h[0].freeze)
        assertEquals(listOf(10119, 10391, 10528), h[0].uids)

        assertFalse(h[1].freeze)
        assertEquals(listOf(10271), h[1].uids)
        assertEquals("provider", h[1].reason)

        assertEquals("repeat", h[2].reason)
        assertFalse(h[3].freeze)
        assertEquals("from module 16", h[4].reason)

        // 2026-12-11T15:53:48.835 UTC
        assertEquals(1797004428835L, h[0].time)
    }

    @Test
    fun freezingRecords() {
        val r = Parsers.freezingRecords(greezer)
        assertEquals(2, r.size)
        val self = r.getValue("com.rd.mipowertakeover")
        assertEquals(10575, self.uid)
        assertEquals(4L, self.count)
        assertEquals(0.97, self.rate, 1e-9)
        assertEquals("Activity Start/1, Activity Resume/1, adj/2", self.thawReason)
    }

    @Test
    fun amEvents() {
        val log = """
            --------- beginning of events
                     1796975604.525  2420  2467 I am_kill : [0,6369,com.android.settings:remote,905,WifiCloudSync,181552]
                     1796975605.9  2420  5817 I am_proc_died: [0,6369,com.android.settings:remote,905,19]
                     1796975606.123  1  1 I auditd  : type=1400 something
        """.trimIndent()
        val e = Parsers.amEvents(log)
        assertEquals(2, e.size)
        assertTrue(e[0].kill)
        assertEquals(1796975604525L, e[0].time)
        assertEquals(6369, e[0].pid)
        assertEquals("com.android.settings:remote", e[0].proc)
        assertEquals("WifiCloudSync", e[0].reason)
        assertFalse(e[1].kill)
        assertEquals(1796975605900L, e[1].time)

        assertTrue(Parsers.procBelongsTo("com.android.settings:remote", "com.android.settings"))
        assertFalse(Parsers.procBelongsTo("com.android.settingsx", "com.android.settings"))
    }

    @Test
    fun latency() {
        // 聊天 App：用訊息時間
        assertEquals(3_000L to "訊息時間", Parsers.latency(10_000, 10_000, 7_000))
        // when 與送達時間幾乎相同：無法判斷
        assertNull(Parsers.latency(10_000, 9_500, null))
        // when 明顯較早：用 when
        assertEquals(5_000L to "通知時間", Parsers.latency(10_000, 5_000, null))
        // 太舊的訊息不列入
        assertNull(Parsers.latency(10L * 86_400_000, 1, 1))
        // 時鐘些微超前：視為 0
        assertEquals(0L to "訊息時間", Parsers.latency(10_000, 0, 12_000))
    }

    @Test
    fun counterDelta() {
        assertEquals(0L, Summary.counterDelta(listOf(5)))
        assertEquals(4L, Summary.counterDelta(listOf(1, 3, 5)))
        // 重開機計數歸零後從 2 重新累加
        assertEquals(6L, Summary.counterDelta(listOf(1, 5, 2)))
    }

    @Test
    fun summaryAndJsonRoundTrip() {
        fun snap(t: Long, count: Long, alive: Boolean) = DiagEvent(
            t, EventType.SNAPSHOT,
            data = JSONObject().put(
                "apps",
                JSONObject().put("a.b", AppSnap(if (alive) listOf(100) else emptyList(), false, count, 0.1).toJson()),
            ),
        )
        val events = listOf(
            snap(1, 2, true),
            DiagEvent(2, EventType.KILL, "a.b", "x"),
            DiagEvent(3, EventType.NOTIFY, "a.b", value = 90_000),
            DiagEvent(4, EventType.NOTIFY, "a.b"),
            snap(5, 7, false),
        ).map { DiagEvent.fromJson(it.toJson())!! }

        val s = Summary.apps(events, listOf("a.b")).single()
        assertEquals(5L, s.freezeCount)
        assertEquals(1, s.kills)
        assertEquals(2, s.notifies)
        assertEquals(listOf(90_000L), s.latencies)
        assertEquals(1, s.slowCount)
        assertFalse(s.latest!!.alive)
    }
}
