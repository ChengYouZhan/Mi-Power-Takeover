package com.rd.mipowertakeover

import com.rd.mipowertakeover.diag.DiagEvent
import com.rd.mipowertakeover.diag.Experiment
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
                     1796988282.535  2420  2468 I am_proc_start: [0,29396,10528,jp.naver.line.android,top-activity,{jp.naver.line.android/jp.naver.line.android.activity.SplashActivity}]
                     1796988290.1  2420  2468 I am_proc_start: [0,29500,10528,jp.naver.line.android,broadcast,{jp.naver.line.android/com.google.firebase.iid.FirebaseInstanceIdReceiver}]
        """.trimIndent()
        val e = Parsers.amEvents(log)
        assertEquals(4, e.size)
        assertEquals(Parsers.AmKind.START, e[2].kind)
        assertEquals(29396, e[2].pid)
        assertEquals("jp.naver.line.android", e[2].proc)
        assertEquals("top-activity jp.naver.line.android/jp.naver.line.android.activity.SplashActivity", e[2].reason)
        assertFalse(Parsers.isPushStart(e[2].reason))
        assertTrue(Parsers.isPushStart(e[3].reason))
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
        // LINE：訊息時間就是通知當下（實測差 4～21ms），不能當延遲
        assertNull(Parsers.latency(10_021, 10_000, 10_000))
        // 訊息時間比通知晚：時鐘不準，無法判斷
        assertNull(Parsers.latency(10_000, 0, 12_000))
    }

    @Test
    fun fcmLog() {
        val dump = """
            12-11 19:02:35.453 net=0: Received com.shopee.tw 0:111%aa
            12-11 19:02:35.474 net=0: No response to broadcast from com.shopee.tw (id=0:111%aa time=8ms priority=NORMAL)
            12-11 19:01:47.583 net=0: Received com.google.android.gm 0:222%bb
            12-11 19:01:47.632 net=0: Successful broadcast to com.google.android.gm (id=0:222%bb time=35ms priority=HIGH)
            12-11 17:26:17.903 net=0: Received org.telegram.messenger.web 0:333%cc
            12-11 17:26:17.925 net=0: Failed to broadcast to stopped app org.telegram.messenger.web (id=0:333%cc time=2ms priority=HIGH)
            12-11 19:12:47.029 net=0: Received jp.naver.line.android 0:444%dd
            12-11 19:12:47.034 net=0: Sending enter doze bit.
        """.trimIndent()
        val now = 1797019200000L // 2026-12-11T20:00Z
        val m = Parsers.fcmLog(dump, now, utc)
        assertEquals(4, m.size)
        assertEquals("com.shopee.tw", m[0].pkg)
        assertEquals(Parsers.FcmResult.NO_RESPONSE, m[0].result)
        assertEquals("NORMAL", m[0].priority)
        assertEquals(Parsers.FcmResult.OK, m[1].result)
        assertEquals(Parsers.FcmResult.STOPPED, m[2].result)
        assertNull(m[3].result)
        assertEquals(1797015755453L, m[0].time) // 2026-12-11T19:02:35.453Z

        // 1 月初讀到 12 月底的紀錄：算去年
        val jan = 1798804800000L // 2027-01-01T12:00Z
        assertEquals(2026, java.time.Instant.ofEpochMilli(Parsers.fcmLog(dump, jan, utc)[0].time).atZone(utc).year)
    }

    @Test
    fun openedAt() {
        val r = Parsers.USAGE_RESUMED
        val p = Parsers.USAGE_PAUSED
        // 19:21:10 開啟 LINE、19:21:12 通知一次湧出
        assertTrue(Parsers.openedAt(listOf(1_000L to r), 3_000))
        // 開了又關，10 秒後出現：仍算開啟時才出現
        assertTrue(Parsers.openedAt(listOf(1_000L to r, 2_000L to p), 12_000))
        // 關掉很久之後才出現：背景送達
        assertFalse(Parsers.openedAt(listOf(1_000L to r, 2_000L to p), 60_000))
        assertFalse(Parsers.openedAt(emptyList(), 60_000))
    }

    @Test
    fun experiment() {
        val pkg = "jp.naver.line.android"
        fun push(t: Long, result: String = "OK") =
            DiagEvent(t, EventType.PUSH, pkg, data = JSONObject().put("result", result))
        fun notify(t: Long, opened: Boolean = false) =
            DiagEvent(t, EventType.NOTIFY, pkg, data = JSONObject().put("opened", opened))
        fun start(t: Long, push: Boolean) =
            DiagEvent(t, EventType.START, pkg, "x：y", data = JSONObject().put("push", push).put("main", true))

        assertEquals(Experiment.Outcome.FCM_OK, Experiment.evaluate(pkg, 0, 60_000, listOf(start(9_000, true), push(10_000), notify(12_000))).outcome)
        assertEquals(Experiment.Outcome.FCM_NO_NOTIFY, Experiment.evaluate(pkg, 0, 60_000, listOf(push(10_000))).outcome)
        assertEquals(Experiment.Outcome.FCM_BLOCKED, Experiment.evaluate(pkg, 0, 60_000, listOf(push(10_000, "STOPPED"))).outcome)
        assertEquals(Experiment.Outcome.RESTARTED, Experiment.evaluate(pkg, 0, 60_000, listOf(start(5_000, false), notify(12_000))).outcome)
        assertEquals(Experiment.Outcome.WAITING, Experiment.evaluate(pkg, 0, 60_000, emptyList()).outcome)
        assertEquals(Experiment.Outcome.NO_FCM, Experiment.evaluate(pkg, 0, 10 * 60_000, emptyList()).outcome)
        // 開啟 App 時才出現的通知不算背景送達
        assertEquals(Experiment.Outcome.NO_FCM, Experiment.evaluate(pkg, 0, 10 * 60_000, listOf(notify(20_000, opened = true))).outcome)
        // 實驗開始前的事件不算
        assertEquals(Experiment.Outcome.WAITING, Experiment.evaluate(pkg, 100_000, 120_000, listOf(push(10_000))).outcome)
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
            // 舊版對 LINE 記錄的假延遲，統計時要排除
            DiagEvent(3, EventType.NOTIFY, "a.b", value = 9),
            DiagEvent(4, EventType.NOTIFY, "a.b"),
            snap(5, 7, false),
        ).map { DiagEvent.fromJson(it.toJson())!! }

        val s = Summary.apps(events, listOf("a.b")).single()
        assertEquals(5L, s.freezeCount)
        assertEquals(1, s.kills)
        assertEquals(3, s.notifies)
        assertEquals(listOf(90_000L), s.latencies)
        assertEquals(1, s.slowCount)
        assertFalse(s.latest!!.alive)
    }
}
