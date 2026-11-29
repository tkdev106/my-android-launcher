package io.github.tkdev106.launcher.core

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/*
 * 2ページ目「ヘルス」（docs/spec.md）の判断。Health Connect から読んだ値を、図のドットの色や表示の文字に直す。
 * 時刻は端末のローカル時刻（LocalDateTime）で受け取る。Instant からの変換は :app で行う。
 */

/** 図のドット1つの色。INK と SIGNAL は点灯（下に縁を敷く）、DIM と FUTURE は消灯 */
enum class Dot { INK, SIGNAL, DIM, FUTURE }

/** ある30分の心拍の最小と最大 */
data class BpmRange(val min: Int, val max: Int)

data class BpmSample(val time: LocalDateTime, val bpm: Int)

enum class SleepStage { DEEP, REM, LIGHT, AWAKE }

data class StageSpan(val stage: SleepStage, val start: LocalDateTime, val end: LocalDateTime)

data class SleepSession(val start: LocalDateTime, val end: LocalDateTime, val stages: List<StageSpan>)

data class SpO2Reading(val time: LocalDateTime, val percent: Double)

data class SpO2Summary(val min: Int, val max: Int, val latest: Int)

/** ページに出す値の全部。null はそのブロックの対象期間にレコードが無いこと */
data class HealthSnapshot(
    val sleep: SleepSession? = null,
    val heart: List<BpmSample> = emptyList(),
    val restingBpm: Int? = null,
    val steps: Long? = null,
    val distanceMeters: Double? = null,
    val activeKcal: Double? = null,
    val spo2: SpO2Summary? = null,
    /** Nothing X が書いたレコードのうち最も新しい更新時刻 */
    val lastSync: LocalDateTime? = null,
)

object HeartGrid {
    const val COLUMNS = 48
    const val ROWS = 10
    private const val LOW = 50
    private const val STEP = 10

    fun column(t: LocalDateTime): Int = (t.hour * 60 + t.minute) / 30

    /** その日の心拍を30分ごとの最小・最大にまとめる。ほかの日のサンプルは捨てる */
    fun buckets(samples: List<BpmSample>, day: LocalDate): List<BpmRange?> {
        val out = arrayOfNulls<BpmRange>(COLUMNS)
        samples.filter { it.time.toLocalDate() == day }.forEach { s ->
            val c = column(s.time)
            val b = out[c]
            out[c] = if (b == null) BpmRange(s.bpm, s.bpm) else BpmRange(minOf(b.min, s.bpm), maxOf(b.max, s.bpm))
        }
        return out.toList()
    }

    /** 最新のサンプルの bpm */
    fun latest(samples: List<BpmSample>): Int? = samples.maxByOrNull { it.time }?.bpm

    private fun row(bpm: Int): Int = Math.floorDiv(bpm - LOW, STEP).coerceIn(0, ROWS - 1)

    /**
     * dots[列][段]。段 0 が一番下（50 bpm 台）。範囲の外は端の段に寄せる。
     * 赤（SIGNAL）はデータがある最後の列の点灯だけ。同期が古いときは「今」の値ではないので使わない。
     */
    fun dots(buckets: List<BpmRange?>, nowColumn: Int, stale: Boolean): List<List<Dot>> {
        val lastDataColumn = buckets.indexOfLast { it != null }
        return List(COLUMNS) { col ->
            val b = buckets.getOrNull(col)
            List(ROWS) { r ->
                val lit = b != null && r in row(b.min)..row(b.max)
                when {
                    lit && col == lastDataColumn && !stale -> Dot.SIGNAL
                    lit -> Dot.INK
                    col <= nowColumn -> Dot.DIM
                    else -> Dot.FUTURE
                }
            }
        }
    }
}

/** 睡眠の帯の1本。x と width は帯の幅（width 引数）に対する位置と長さ */
data class SleepBar(val stage: SleepStage, val x: Float, val width: Float)

object Sleep {
    /**
     * Health Connect の段階の番号（SleepSessionRecord.StageType）を4つに寄せる。
     * SLEEPING と UNKNOWN は段階の分からない眠りなので浅いとして描く。
     */
    fun stageOf(type: Int): SleepStage = when (type) {
        5 -> SleepStage.DEEP
        6 -> SleepStage.REM
        1, 3, 7 -> SleepStage.AWAKE
        else -> SleepStage.LIGHT
    }

    /** 直近24時間（now を含む）で終わったセッションのうち、最も新しく終わったもの */
    fun pick(sessions: List<SleepSession>, now: LocalDateTime): SleepSession? =
        sessions.filter { !it.end.isAfter(now) && it.end.isAfter(now.minusHours(24)) }.maxByOrNull { it.end }

    /** 就寝〜起床の長さ。覚醒も含める（Nothing X の表示に合わせる） */
    fun total(s: SleepSession): Duration = Duration.between(s.start, s.end)

    fun durations(s: SleepSession): Map<SleepStage, Duration> =
        SleepStage.entries.associateWith { st ->
            s.stages.filter { it.stage == st }.fold(Duration.ZERO) { acc, sp -> acc + Duration.between(sp.start, sp.end) }
        }

    /** 隣との間を1あけ、短すぎて見えなくならないよう最小 1.5 にする */
    fun bars(s: SleepSession, width: Float): List<SleepBar> {
        val all = total(s).toMillis().toFloat()
        if (all <= 0f) return emptyList()
        return s.stages.sortedBy { it.start }.map { sp ->
            val x = Duration.between(s.start, sp.start).toMillis() / all * width
            val w = Duration.between(sp.start, sp.end).toMillis() / all * width - 1f
            SleepBar(sp.stage, x, maxOf(w, 1.5f))
        }
    }
}

object StepsProgress {
    const val DOTS = 40
    const val DEFAULT_GOAL = 8000

    /** 1個 = 目標 ÷ 40 歩。今どこまで来たかの1個だけ赤。目標を超えたら全部点灯で赤なし */
    fun dots(steps: Long, goal: Int, stale: Boolean): List<Dot> {
        if (steps >= goal) return List(DOTS) { Dot.INK }
        val n = floor(steps / (goal / DOTS.toDouble())).toInt()
        return List(DOTS) { i ->
            when {
                i < n -> Dot.INK
                i == n && !stale -> Dot.SIGNAL
                else -> Dot.DIM
            }
        }
    }

    fun percent(steps: Long, goal: Int): Int = (steps * 100.0 / goal).roundToInt()

    /** 編集モードで打った目標。1 未満や数でないものは受け付けない */
    fun parseGoal(text: String): Int? = text.trim().replace(",", "").toIntOrNull()?.takeIf { it > 0 }
}

object SpO2 {
    const val DOTS = 11
    private const val LOW = 90

    fun summarize(readings: List<SpO2Reading>): SpO2Summary? {
        if (readings.isEmpty()) return null
        val values = readings.map { it.percent.roundToInt() }
        return SpO2Summary(values.min(), values.max(), readings.maxBy { it.time }.percent.roundToInt())
    }

    private fun index(v: Int) = (v - LOW).coerceIn(0, DOTS - 1)

    /** 90〜100% の11個。今日の最小〜最大を点灯、最新値を赤。90 未満は 90 に寄せる */
    fun dots(s: SpO2Summary, stale: Boolean): List<Dot> = List(DOTS) { i ->
        when {
            i == index(s.latest) -> if (stale) Dot.INK else Dot.SIGNAL
            i in index(s.min)..index(s.max) -> Dot.INK
            else -> Dot.DIM
        }
    }
}

object HealthSync {
    /** 同期が古いとみなすまでの時間（docs/spec.md では目安） */
    val STALE_AFTER: Duration = Duration.ofHours(2)

    fun isStale(lastSync: LocalDateTime?, now: LocalDateTime): Boolean =
        lastSync == null || Duration.between(lastSync, now) > STALE_AFTER

    /** 例: `SYNC 22:04`、`SYNC 18:52 · 3H AGO`、`SYNC MON 18:52 · 27H AGO` */
    fun label(lastSync: LocalDateTime?, now: LocalDateTime): String {
        if (lastSync == null) return "SYNC --:--"
        val day = if (lastSync.toLocalDate() == now.toLocalDate()) "" else HealthText.weekday(lastSync.toLocalDate()) + " "
        val ago = if (isStale(lastSync, now)) " · ${Duration.between(lastSync, now).toHours()}H AGO" else ""
        return "SYNC $day${HealthText.clock(lastSync)}$ago"
    }
}

/** 表記はすべて英字（1ページ目の時計と同じく端末の言語に引きずられない） */
object HealthText {
    private val header = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val weekday = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)

    /** 例: `HEALTH · TUE 10 NOV` */
    fun header(date: LocalDate): String = "HEALTH · " + date.format(header).uppercase(Locale.ENGLISH)

    fun clock(t: LocalDateTime): String = t.format(clock)

    fun weekday(d: LocalDate): String = d.format(weekday).uppercase(Locale.ENGLISH)

    fun sleepRange(s: SleepSession): String = "${clock(s.start)} → ${clock(s.end)}"

    /** 睡眠の大きな数字。分は2桁（例: 6 と 42、7 と 05） */
    fun hoursMinutes(d: Duration): Pair<String, String> = d.toHours().toString() to "%02d".format(d.toMinutesPart())

    /** 凡例の時間。例: `1:12` */
    fun hm(d: Duration): String = "${d.toHours()}:%02d".format(d.toMinutesPart())

    fun steps(n: Long): String = "%,d".format(Locale.ENGLISH, n)

    /** km の小数1桁 */
    fun km(meters: Double): String = "%.1f".format(Locale.ENGLISH, meters / 1000.0)

    fun kcal(kcal: Double): String = kcal.roundToLong().toString()

    fun goal(goal: Int): String = "%,d".format(Locale.ENGLISH, goal)
}
