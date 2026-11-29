package io.github.tkdev106.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.health.connect.AggregateRecordsRequest
import android.health.connect.AggregateRecordsResponse
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.ReadRecordsRequestUsingFilters
import android.health.connect.ReadRecordsResponse
import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.ActiveCaloriesBurnedRecord
import android.health.connect.datatypes.AggregationType
import android.health.connect.datatypes.DataOrigin
import android.health.connect.datatypes.DistanceRecord
import android.health.connect.datatypes.HeartRateRecord
import android.health.connect.datatypes.OxygenSaturationRecord
import android.health.connect.datatypes.Record
import android.health.connect.datatypes.RestingHeartRateRecord
import android.health.connect.datatypes.SleepSessionRecord
import android.health.connect.datatypes.StepsRecord
import android.os.Bundle
import android.os.OutcomeReceiver
import android.view.Gravity
import android.widget.TextView
import io.github.tkdev106.launcher.Ui.dp
import io.github.tkdev106.launcher.core.BpmSample
import io.github.tkdev106.launcher.core.HealthSnapshot
import io.github.tkdev106.launcher.core.Sleep
import io.github.tkdev106.launcher.core.SleepSession
import io.github.tkdev106.launcher.core.SpO2
import io.github.tkdev106.launcher.core.SpO2Reading
import io.github.tkdev106.launcher.core.StageSpan
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executor

/**
 * 2ページ目に出す値を Health Connect から読む（CMF Watch → Nothing X → Health Connect）。
 * Android 14 からは Health Connect が OS に入っているので、Jetpack の client を足さずに OS の API を使う。
 * 読むのはページが見えている間だけで、裏では読まない。
 */
class HealthSource(private val context: Context) {
    private val manager: HealthConnectManager? = context.getSystemService(HealthConnectManager::class.java)

    val permitted: Boolean get() = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun read(onDone: (HealthSnapshot) -> Unit) {
        val hc = manager
        if (hc == null || !permitted) {
            onDone(HealthSnapshot())
            return
        }
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val nowLocal = LocalDateTime.ofInstant(now, zone)
        val midnight = nowLocal.toLocalDate().atStartOfDay(zone).toInstant()
        val reading = Reading(hc, context.mainExecutor, zone, onDone)

        reading.records(SleepSessionRecord::class.java, now.minusSeconds(36 * 3600L), now) { list ->
            val sessions = list.map { r ->
                SleepSession(local(r.startTime, zone), local(r.endTime, zone), r.stages.map { StageSpan(Sleep.stageOf(it.type), local(it.startTime, zone), local(it.endTime, zone)) })
            }
            reading.result = reading.result.copy(sleep = Sleep.pick(sessions, nowLocal))
        }
        reading.records(HeartRateRecord::class.java, midnight, now) { list ->
            reading.result = reading.result.copy(heart = list.flatMap { r -> r.samples.map { BpmSample(local(it.time, zone), it.beatsPerMinute.toInt()) } })
        }
        reading.records(RestingHeartRateRecord::class.java, now.minusSeconds(7 * 86400L), now) { list ->
            reading.result = reading.result.copy(restingBpm = list.maxByOrNull { it.time }?.beatsPerMinute?.toInt())
        }
        reading.records(OxygenSaturationRecord::class.java, midnight, now) { list ->
            reading.result = reading.result.copy(spo2 = SpO2.summarize(list.map { SpO2Reading(local(it.time, zone), it.percentage.value) }))
        }
        // 歩数の生のレコードは最終同期の時刻を知るためだけに読む（合計は重複を除く aggregate で取る）
        reading.records(StepsRecord::class.java, midnight, now) { }
        reading.total(StepsRecord.STEPS_COUNT_TOTAL, midnight, now) { reading.result = reading.result.copy(steps = it) }
        reading.total(DistanceRecord.DISTANCE_TOTAL, midnight, now) { reading.result = reading.result.copy(distanceMeters = it?.inMeters) }
        // Energy は小さいカロリー（cal）で返るので kcal に直す
        reading.total(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, midnight, now) { reading.result = reading.result.copy(activeKcal = it?.inCalories?.div(1000.0)) }
        reading.start()
    }

    /** 読み出しをいくつも並べて投げ、全部返ってきたら1度だけ渡す。返りは主の線で受けるので排他は要らない */
    private class Reading(
        private val hc: HealthConnectManager,
        private val executor: Executor,
        private val zone: ZoneId,
        private val onDone: (HealthSnapshot) -> Unit,
    ) {
        var result = HealthSnapshot()
        private var lastSync: Instant? = null
        private val calls = ArrayList<() -> Unit>()
        private var pending = 0

        fun <T : Record> records(type: Class<T>, from: Instant, to: Instant, use: (List<T>) -> Unit) {
            calls += {
                val request = ReadRecordsRequestUsingFilters.Builder(type)
                    .setTimeRangeFilter(TimeInstantRangeFilter.Builder().setStartTime(from).setEndTime(to).build())
                    .addDataOrigins(ORIGIN)
                    .setPageSize(5000)
                    .build()
                runCatching {
                    hc.readRecords(request, executor, object : OutcomeReceiver<ReadRecordsResponse<T>, HealthConnectException> {
                        override fun onResult(response: ReadRecordsResponse<T>) {
                            val list = response.records
                            list.maxOfOrNull { it.metadata.lastModifiedTime }?.let { t ->
                                val seen = lastSync
                                if (seen == null || t.isAfter(seen)) lastSync = t
                            }
                            use(list)
                            done()
                        }

                        override fun onError(error: HealthConnectException) = done()
                    })
                }.onFailure { done() }
            }
        }

        fun <T : Any> total(type: AggregationType<T>, from: Instant, to: Instant, use: (T?) -> Unit) {
            calls += {
                val request = AggregateRecordsRequest.Builder<T>(TimeInstantRangeFilter.Builder().setStartTime(from).setEndTime(to).build())
                    .addAggregationType(type)
                    .addDataOriginsFilter(ORIGIN)
                    .build()
                runCatching {
                    hc.aggregate(request, executor, object : OutcomeReceiver<AggregateRecordsResponse<T>, HealthConnectException> {
                        override fun onResult(response: AggregateRecordsResponse<T>) {
                            use(response.get(type))
                            done()
                        }

                        override fun onError(error: HealthConnectException) = done()
                    })
                }.onFailure { done() }
            }
        }

        fun start() {
            pending = calls.size
            calls.forEach { it() }
        }

        private fun done() {
            pending--
            if (pending == 0) onDone(result.copy(lastSync = lastSync?.let { local(it, zone) }))
        }
    }

    companion object {
        const val NOTHING_X = "com.nothing.smartcenter"

        /**
         * 読むのは Nothing X（＝時計）が書いたものだけ。Pixel 本体の歩数など、ほかのアプリが書いた分まで足すと
         * Nothing X の表示より多くなるため（aggregate の重複除きは同じ時間帯の重なりしか見ない）
         */
        private val ORIGIN = DataOrigin.Builder().setPackageName(NOTHING_X).build()

        val PERMISSIONS = arrayOf(
            "android.permission.health.READ_SLEEP",
            "android.permission.health.READ_HEART_RATE",
            "android.permission.health.READ_RESTING_HEART_RATE",
            "android.permission.health.READ_STEPS",
            "android.permission.health.READ_DISTANCE",
            "android.permission.health.READ_ACTIVE_CALORIES_BURNED",
            "android.permission.health.READ_OXYGEN_SATURATION",
        )

        private fun local(t: Instant, zone: ZoneId): LocalDateTime = LocalDateTime.ofInstant(t, zone)

        /** Nothing X のトップを開く。睡眠などのページへ直接飛ぶ入口は公開されていないので使わない。入っていなければ何もしない */
        fun openNothingX(context: Context) {
            val intent = context.packageManager.getLaunchIntentForPackage(NOTHING_X) ?: return
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }

        /** 2度断ると権限の画面が出なくなるので、そのあとは Health Connect の権限の画面を開く */
        fun manageIntent(context: Context): Intent =
            Intent(HealthConnectManager.ACTION_MANAGE_HEALTH_PERMISSIONS).putExtra(Intent.EXTRA_PACKAGE_NAME, context.packageName)
    }

    /**
     * 権限の使い道を説明する画面。Health Connect はこれを宣言したアプリにしか権限のダイアログを出さない。
     * 中身は最小限の1枚にする（説明のためだけに画面の部品を増やさない）。
     */
    class RationaleActivity : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(TextView(this).apply {
                text = getString(R.string.health_rationale)
                textSize = 15f
                setTextColor(Ui.TEXT)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(24), dp(24), dp(24))
            })
        }
    }
}
