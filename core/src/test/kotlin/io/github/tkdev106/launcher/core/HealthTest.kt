package io.github.tkdev106.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

private val TODAY = LocalDate.of(2026, 11, 10)
private fun at(h: Int, m: Int = 0, day: LocalDate = TODAY) = day.atTime(h, m)

class HeartGridTest {
    private fun empty() = MutableList<BpmRange?>(HeartGrid.COLUMNS) { null }

    @Test
    fun `心拍は30分ごとの最小と最大にまとめる`() {
        val b = HeartGrid.buckets(listOf(BpmSample(at(9, 0), 70), BpmSample(at(9, 29), 82), BpmSample(at(9, 30), 65)), TODAY)
        assertEquals(BpmRange(70, 82), b[18])
        assertEquals(BpmRange(65, 65), b[19])
        assertNull(b[17])
    }

    @Test
    fun `ほかの日の心拍は図に入れない`() {
        val b = HeartGrid.buckets(listOf(BpmSample(at(23, 50, TODAY.minusDays(1)), 60)), TODAY)
        assertTrue(b.all { it == null })
    }

    @Test
    fun `最新の心拍は最も新しいサンプルの値`() {
        assertEquals(72, HeartGrid.latest(listOf(BpmSample(at(22, 0), 72), BpmSample(at(8, 0), 90))))
        assertNull(HeartGrid.latest(emptyList()))
    }

    @Test
    fun `最小から最大にかかる段をすべて点灯する`() {
        val b = empty().apply { this[10] = BpmRange(62, 81) }
        val col = HeartGrid.dots(b, nowColumn = 20, stale = true)[10]
        assertEquals(listOf(Dot.DIM, Dot.INK, Dot.INK, Dot.INK, Dot.DIM), col.take(5))
    }

    @Test
    fun `50未満は一番下の段、150以上は一番上の段に寄せる`() {
        val b = empty().apply { this[3] = BpmRange(41, 45); this[4] = BpmRange(155, 170) }
        val dots = HeartGrid.dots(b, nowColumn = 20, stale = true)
        assertEquals(listOf(0), dots[3].indices.filter { dots[3][it] == Dot.INK })
        assertEquals(listOf(9), dots[4].indices.filter { dots[4][it] == Dot.INK })
    }

    @Test
    fun `データがある最後の列の点灯だけ赤にする`() {
        val b = empty().apply { this[10] = BpmRange(60, 60); this[12] = BpmRange(70, 70) }
        val dots = HeartGrid.dots(b, nowColumn = 13, stale = false)
        assertEquals(Dot.INK, dots[10][1])
        assertEquals(Dot.SIGNAL, dots[12][2])
    }

    @Test
    fun `同期が古いときは最新の列も赤にしない`() {
        val b = empty().apply { this[12] = BpmRange(70, 70) }
        assertEquals(Dot.INK, HeartGrid.dots(b, nowColumn = 13, stale = true)[12][2])
    }

    @Test
    fun `消灯は今より前なら経過済み、後ならこれからの色`() {
        val dots = HeartGrid.dots(empty(), nowColumn = 20, stale = false)
        assertTrue(dots[20].all { it == Dot.DIM })
        assertTrue(dots[21].all { it == Dot.FUTURE })
    }

    @Test
    fun `時刻から列を決める`() {
        assertEquals(0, HeartGrid.column(at(0, 29)))
        assertEquals(44, HeartGrid.column(at(22, 10)))
        assertEquals(47, HeartGrid.column(at(23, 59)))
    }
}

class SleepTest {
    private val night = SleepSession(
        at(0, 48), at(7, 30),
        listOf(
            StageSpan(SleepStage.LIGHT, at(0, 48), at(1, 48)),
            StageSpan(SleepStage.DEEP, at(1, 48), at(3, 0)),
            StageSpan(SleepStage.AWAKE, at(3, 0), at(3, 28)),
            StageSpan(SleepStage.REM, at(3, 28), at(4, 54)),
            StageSpan(SleepStage.LIGHT, at(4, 54), at(7, 30)),
        ),
    )

    @Test
    fun `Health Connect の段階を4つに寄せる`() {
        assertEquals(SleepStage.DEEP, Sleep.stageOf(5))
        assertEquals(SleepStage.REM, Sleep.stageOf(6))
        assertEquals(SleepStage.LIGHT, Sleep.stageOf(4))
        assertEquals(listOf(SleepStage.AWAKE, SleepStage.AWAKE, SleepStage.AWAKE), listOf(1, 3, 7).map(Sleep::stageOf))
        // SLEEPING と UNKNOWN は浅いとして描く
        assertEquals(listOf(SleepStage.LIGHT, SleepStage.LIGHT), listOf(2, 0).map(Sleep::stageOf))
    }

    @Test
    fun `合計は就寝から起床までの長さで覚醒も含む`() {
        assertEquals(Duration.ofMinutes(6 * 60 + 42), Sleep.total(night))
    }

    @Test
    fun `段階ごとの時間を足し合わせる`() {
        val d = Sleep.durations(night)
        assertEquals(Duration.ofMinutes(72), d[SleepStage.DEEP])
        assertEquals(Duration.ofMinutes(86), d[SleepStage.REM])
        assertEquals(Duration.ofMinutes(216), d[SleepStage.LIGHT])
        assertEquals(Duration.ofMinutes(28), d[SleepStage.AWAKE])
    }

    @Test
    fun `直近24時間で終わった最新のセッションを選ぶ`() {
        val nap = SleepSession(at(13, 0), at(13, 40), emptyList())
        val old = SleepSession(at(1, 0, TODAY.minusDays(1)), at(7, 0, TODAY.minusDays(1)), emptyList())
        assertEquals(nap, Sleep.pick(listOf(night, nap, old), at(22, 10)))
        assertEquals(night, Sleep.pick(listOf(night, old), at(22, 10)))
        assertNull(Sleep.pick(listOf(old), at(22, 10)))
    }

    @Test
    fun `帯の位置と長さは全体に対する割合で、隣との間を1あける`() {
        val bars = Sleep.bars(SleepSession(at(0), at(4), listOf(StageSpan(SleepStage.DEEP, at(0), at(1)), StageSpan(SleepStage.REM, at(1), at(4)))), 400f)
        assertEquals(0f, bars[0].x, 0.01f)
        assertEquals(99f, bars[0].width, 0.01f)
        assertEquals(100f, bars[1].x, 0.01f)
        assertEquals(299f, bars[1].width, 0.01f)
    }

    @Test
    fun `短い段階も最小の幅を下回らない`() {
        val s = SleepSession(at(0), at(8), listOf(StageSpan(SleepStage.AWAKE, at(1), at(1, 1))))
        assertEquals(1.5f, Sleep.bars(s, 372f)[0].width, 0.001f)
    }
}

class StepsProgressTest {
    @Test
    fun `1個は目標の40分の1で、来たところの1個だけ赤`() {
        val dots = StepsProgress.dots(6284, 8000, stale = false)
        assertEquals(31, dots.count { it == Dot.INK })
        assertEquals(Dot.SIGNAL, dots[31])
        assertTrue(dots.drop(32).all { it == Dot.DIM })
    }

    @Test
    fun `同期が古いときは赤の代わりに消灯`() {
        val dots = StepsProgress.dots(6284, 8000, stale = true)
        assertEquals(Dot.DIM, dots[31])
        assertFalse(dots.contains(Dot.SIGNAL))
    }

    @Test
    fun `目標に届いたら全部点灯で赤なし`() {
        assertTrue(StepsProgress.dots(8000, 8000, stale = false).all { it == Dot.INK })
    }

    @Test
    fun `割合は四捨五入`() {
        assertEquals(79, StepsProgress.percent(6284, 8000))
        assertEquals(57, StepsProgress.percent(4553, 8000))
    }

    @Test
    fun `目標はカンマ付きの数も読み、1未満は受け付けない`() {
        assertEquals(10000, StepsProgress.parseGoal(" 10,000 "))
        assertNull(StepsProgress.parseGoal("0"))
        assertNull(StepsProgress.parseGoal("abc"))
    }
}

class SpO2Test {
    @Test
    fun `今日の最小と最大と最新をまとめる`() {
        val s = SpO2.summarize(listOf(SpO2Reading(at(3), 94.0), SpO2Reading(at(21), 97.2), SpO2Reading(at(12), 99.0)))
        assertEquals(SpO2Summary(94, 99, 97), s)
        assertNull(SpO2.summarize(emptyList()))
    }

    @Test
    fun `最小から最大を点灯し最新を赤にする`() {
        val dots = SpO2.dots(SpO2Summary(94, 99, 97), stale = false)
        assertEquals(List(4) { Dot.DIM }, dots.take(4))
        assertEquals(listOf(Dot.INK, Dot.INK, Dot.INK, Dot.SIGNAL, Dot.INK, Dot.INK), dots.subList(4, 10))
        assertEquals(Dot.DIM, dots[10])
    }

    @Test
    fun `同期が古いときは最新も白`() {
        assertFalse(SpO2.dots(SpO2Summary(94, 99, 97), stale = true).contains(Dot.SIGNAL))
    }

    @Test
    fun `90未満は90のドットに寄せる`() {
        val dots = SpO2.dots(SpO2Summary(85, 92, 88), stale = false)
        assertEquals(Dot.SIGNAL, dots[0])
        assertEquals(listOf(Dot.INK, Dot.INK), dots.subList(1, 3))
    }
}

class HealthSyncTest {
    @Test
    fun `今日の2時間以内の同期は時刻だけ`() {
        assertEquals("SYNC 22:04", HealthSync.label(at(22, 4), at(22, 10)))
        assertFalse(HealthSync.isStale(at(22, 4), at(22, 10)))
    }

    @Test
    fun `2時間を超えたら経過を切り捨ての時間で付ける`() {
        assertEquals("SYNC 18:52 · 3H AGO", HealthSync.label(at(18, 52), at(22, 10)))
        assertTrue(HealthSync.isStale(at(18, 52), at(22, 10)))
    }

    @Test
    fun `今日でない同期には曜日を付ける`() {
        val mon = TODAY.minusDays(1)
        assertEquals("SYNC MON 18:52 · 27H AGO", HealthSync.label(at(18, 52, mon), at(22, 10)))
        assertEquals("SYNC MON 23:50", HealthSync.label(at(23, 50, mon), at(0, 30)))
    }

    @Test
    fun `一度も同期していなければ古いとみなす`() {
        assertTrue(HealthSync.isStale(null, at(22, 10)))
        assertEquals("SYNC --:--", HealthSync.label(null, at(22, 10)))
    }
}

class HealthTextTest {
    @Test
    fun `見出しは英字の大文字の曜日と日と月`() {
        assertEquals("HEALTH · TUE 10 NOV", HealthText.header(TODAY))
    }

    @Test
    fun `数の書き方`() {
        assertEquals("6,284", HealthText.steps(6284))
        assertEquals("4.4", HealthText.km(4380.0))
        assertEquals("268", HealthText.kcal(267.6))
        assertEquals("1:12", HealthText.hm(Duration.ofMinutes(72)))
        assertEquals("6" to "42", HealthText.hoursMinutes(Duration.ofMinutes(402)))
        assertEquals("7" to "05", HealthText.hoursMinutes(Duration.ofMinutes(425)))
    }

    @Test
    fun `睡眠の右上は就寝と起床の時刻`() {
        assertEquals("00:48 → 07:30", HealthText.sleepRange(SleepSession(at(0, 48), at(7, 30), emptyList())))
    }
}
