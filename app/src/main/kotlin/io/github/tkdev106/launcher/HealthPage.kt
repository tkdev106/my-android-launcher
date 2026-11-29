package io.github.tkdev106.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import io.github.tkdev106.launcher.Ui.dp
import io.github.tkdev106.launcher.core.Dot
import io.github.tkdev106.launcher.core.DotGlyphs
import io.github.tkdev106.launcher.core.HealthSnapshot
import io.github.tkdev106.launcher.core.HealthSync
import io.github.tkdev106.launcher.core.HealthText
import io.github.tkdev106.launcher.core.HeartGrid
import io.github.tkdev106.launcher.core.Sleep
import io.github.tkdev106.launcher.core.SleepStage
import io.github.tkdev106.launcher.core.SpO2
import io.github.tkdev106.launcher.core.StepsProgress
import java.time.LocalDateTime

/** 2ページ目の色（docs/spec.md「2ページ目（ヘルス）」のデザインの値） */
private object HC {
    val INK = Color.parseColor("#FFF1F0EC")
    val INK_2 = Color.parseColor("#FFE8E6E1")
    val SIGNAL = Color.parseColor("#FFF2412F")
    val DIM = Color.parseColor("#29F1F0EC")
    val FUTURE = Color.parseColor("#12F1F0EC")
    val REM = Color.parseColor("#B8F1F0EC")
    val LIGHT = Color.parseColor("#73F1F0EC")
    val BASE = Color.parseColor("#4DF1F0EC")
    val NODATA = Color.parseColor("#80F1F0EC")
    val RING = Color.parseColor("#66000000")
    val OUTLINE = Color.parseColor("#4D000000")
    val SHADOW = Color.parseColor("#8C000000")
    val SURFACE = Color.parseColor("#800B0B0A")
    val STROKE_2 = Color.parseColor("#52F1F0EC")

    fun of(d: Dot) = when (d) {
        Dot.INK -> INK
        Dot.SIGNAL -> SIGNAL
        Dot.DIM -> DIM
        Dot.FUTURE -> FUTURE
    }
}

/** 何を出すか。permitted が false なら全部「--」にし、どこを押しても権限を求める */
data class HealthView(val data: HealthSnapshot, val permitted: Boolean, val now: LocalDateTime, val stepGoal: Int) {
    val stale get() = permitted && HealthSync.isStale(data.lastSync, now)
    val shown get() = if (permitted) data else HealthSnapshot()
}

/**
 * 2ページ目「ヘルス」。面は描かず、壁紙の上に文字と点だけを置く。
 * 配置は固定なので、各ブロックは決まった高さの View にして Canvas で直に描く（部品を重ねるより軽い）。
 */
class HealthPage(context: Context, private val onOpen: () -> Unit, private val onAllow: () -> Unit) : LinearLayout(context) {
    private val header = Header(context)
    private val allow = AllowRow(context)
    private val sleep = SleepBlock(context)
    private val heart = HeartBlock(context)
    private val steps = StepsBlock(context)
    private val spo2 = SpO2Block(context)
    private val blocks = listOf(sleep, heart, steps, spo2)
    private var permitted = true

    init {
        orientation = VERTICAL
        // タップ範囲は内容から左右に 12 はみ出す（内容は x 20–392、押せるのは 8–404）
        // 上は1ページ目の時計と同じ高さから。下はページ点とドックの分をあける
        setPadding(dp(8), dp(32), dp(8), dp(HomeLayout.BOTTOM_BAR))
        // 見出しは同期表示のタップ範囲を上下に 12 ずつ広げて高さ 44 にする。その分を前後の間から引く
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = -dp(12) })
        addView(allow, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(16 - 12); leftMargin = dp(12); rightMargin = dp(12) })
        addView(sleep, LayoutParams(LayoutParams.MATCH_PARENT, dp(165)))
        addView(heart, LayoutParams(LayoutParams.MATCH_PARENT, dp(225)).apply { topMargin = dp(12) })
        addView(steps, LayoutParams(LayoutParams.MATCH_PARENT, dp(128)).apply { topMargin = dp(12) })
        addView(spo2, LayoutParams(LayoutParams.MATCH_PARENT, dp(89)).apply { topMargin = dp(12) })

        blocks.forEach { b -> b.setOnClickListener { if (permitted) onOpen() else onAllow() } }
        allow.setOnClickListener { onAllow() }
        header.onSync = { if (permitted) onOpen() else onAllow() }
        setOnClickListener { if (!permitted) onAllow() }
        sleep.contentDescription = "Sleep"
        heart.contentDescription = "Heart rate"
        steps.contentDescription = "Steps"
        spo2.contentDescription = "SpO2"
    }

    fun update(v: HealthView) {
        permitted = v.permitted
        // 許可が無いときだけ、ページのどこを押しても権限を求める
        isClickable = !v.permitted
        allow.visibility = if (v.permitted) GONE else VISIBLE
        (sleep.layoutParams as LayoutParams).topMargin = dp(if (v.permitted) 10 - 12 else 10)
        sleep.requestLayout()
        header.view = v
        val a = when {
            !v.permitted -> 0.4f
            v.stale -> 0.45f
            else -> 1f
        }
        blocks.forEach { it.alpha = a; it.view = v }
    }
}

/**
 * ドットの数字を描く Paint。measureText を字形の幅に差し替え、文字の部品（chain など）と同じように並べられるようにする。
 * 字の箱の高さ 0.7 × size にドットの縁まで収め、ベースライン＝箱の下端に置く。
 */
private class DotPaint(private val size: Float) : Paint(Paint.ANTI_ALIAS_FLAG) {
    private val cap get() = size * 0.7f
    private val unit get() = cap / (DotGlyphs.HEIGHT + DotGlyphs.DIAMETER)

    /** 字形の幅はドットの中心で測っているので、両端のドットの半径ぶん（合わせて直径1つ）を足す。足さないと単位が数字に食い込む */
    override fun measureText(text: String): Float = if (text.isEmpty()) 0f else (DotGlyphs.width(text) + DotGlyphs.DIAMETER) * unit

    fun draw(canvas: Canvas, text: String, x: Float, baseline: Float) {
        val u = unit
        val r = DotGlyphs.DIAMETER * u / 2f
        val top = baseline - cap
        DotGlyphs.layout(text).forEach { canvas.drawCircle(x + r + it.x * u, top + r + it.y * u, r, this) }
    }
}

/** 壁紙の上に直に描くブロックの土台。寸法は dp で書き、ここで px に直す */
private abstract class Block(context: Context) : View(context) {
    protected val d = resources.displayMetrics.density
    protected val mono: Typeface = Ui.mono(context)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    var view: HealthView? = null
        set(v) { field = v; invalidate() }

    init {
        isClickable = true
        isFocusable = true
    }

    protected fun px(v: Float) = v * d
    protected val left0 get() = px(12f)
    protected val right0 get() = width - px(12f)

    protected fun text(face: Typeface, size: Float, spacing: Float, color: Int, shadow: Boolean = true) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = face
        textSize = px(size)
        letterSpacing = spacing
        this.color = color
        if (shadow) setShadowLayer(px(8f), 0f, px(1f), HC.SHADOW)
    }

    /** 数字はドットの字形（core の DotGlyphs）で描く。字の高さ（ベースラインから上）は 0.7 × size */
    protected fun digits(size: Float, color: Int = HC.INK) = DotPaint(px(size)).apply {
        this.color = color
        setShadowLayer(px(8f), 0f, px(1f), HC.SHADOW)
    }

    /** 高さ h の行の真ん中に文字の行を置いたときのベースライン */
    protected fun centered(top: Float, h: Float, p: Paint): Float {
        val fm = p.fontMetrics
        return top + px(h) / 2f - (fm.ascent + fm.descent) / 2f
    }

    /** 文字を左から順に並べる。返り値は書き終わりの x */
    protected fun Canvas.chain(x: Float, baseline: Float, vararg parts: Pair<String, Paint>): Float {
        var at = x
        parts.forEach { (s, p) ->
            if (p is DotPaint) p.draw(this, s, at, baseline) else drawText(s, at, baseline, p)
            at += p.measureText(s)
        }
        return at
    }

    protected fun widthOf(vararg parts: Pair<String, Paint>) = parts.sumOf { (s, p) -> p.measureText(s).toDouble() }.toFloat()

    protected val label = text(mono, 11f, 0.16f, HC.INK_2)
    protected val labelValue = text(mono, 11f, 0.16f, HC.INK)

    /** ラベル行（高さ 14）。左に見出し、右に値を右寄せで */
    protected fun Canvas.labelRow(name: String, vararg right: Pair<String, Paint>) {
        val top = px(14f)
        val base = centered(top, 14f, label)
        drawText(name, left0, base, label)
        chain(right0 - widthOf(*right), base, *right)
    }

    /** 点灯ドットは先に直径 +3 の縁を敷く（明るい壁紙の上でも読めるように）。消灯には敷かない */
    protected fun Canvas.dot(cx: Float, cy: Float, diameter: Float, dot: Dot) {
        if (dot == Dot.INK || dot == Dot.SIGNAL) {
            fill.color = HC.RING
            drawCircle(cx, cy, px(diameter + 3f) / 2f, fill)
        }
        fill.color = HC.of(dot)
        drawCircle(cx, cy, px(diameter) / 2f, fill)
    }

    protected fun Canvas.roundRect(l: Float, t: Float, r: Float, b: Float, radius: Float, color: Int) {
        fill.color = color
        rect.set(l, t, r, b)
        drawRoundRect(rect, radius, radius, fill)
    }

    protected fun Canvas.line(l: Float, t: Float, r: Float, color: Int) {
        fill.color = color
        drawRect(l, t, r, t + px(1f), fill)
    }
}

/** 見出し（高さ 20）。左に日付、右に最終同期。同期表示は上下に 12 広げた 44 の高さで押せる */
private class Header(context: Context) : Block(context) {
    private val syncText = text(mono, 11f, 0.16f, HC.INK)
    private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HC.INK }
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HC.INK; style = Paint.Style.STROKE; strokeWidth = px(1f) }
    private var downX = 0f
    private var syncLeft = Float.MAX_VALUE
    var onSync: () -> Unit = {}

    init {
        setOnClickListener { if (downX >= syncLeft - px(12f) || view?.permitted == false) onSync() }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) downX = event.x
        return super.dispatchTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val v = view ?: return
        val top = px(12f)
        val base = centered(top, 20f, label)
        canvas.drawText(HealthText.header(v.now.toLocalDate()), left0, base, label)
        if (!v.permitted) {
            syncLeft = Float.MAX_VALUE
            return
        }
        val s = HealthSync.label(v.data.lastSync, v.now)
        val x = right0 - syncText.measureText(s)
        canvas.drawText(s, x, base, syncText)
        val cx = x - px(8f) - px(3f)
        val cy = top + px(10f)
        if (v.stale) canvas.drawCircle(cx, cy, px(3f) - px(0.5f), dotRing) else canvas.drawCircle(cx, cy, px(3f), dotFill)
        syncLeft = cx - px(3f)
    }
}

/** 許可なしのときだけ出す1行。壁紙の上の文字ではなく面の上なので影は付けない */
private class AllowRow(context: Context) : Block(context) {
    // 日本語は端末の書体（Pixel では Noto Sans CJK JP）に任せる。Noto Sans JP を同梱すると APK が数 MB 太るため
    private val words = text(Ui.sans(context), 13f, 0f, HC.INK, shadow = false)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HC.STROKE_2; style = Paint.Style.STROKE; strokeWidth = px(1f) }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HC.INK; style = Paint.Style.STROKE; strokeWidth = px(1.5f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val box = RectF()

    init {
        contentDescription = TEXT
        visibility = GONE
    }

    override fun onDraw(canvas: Canvas) {
        val r = px(24f)
        canvas.roundRect(0f, 0f, width.toFloat(), height.toFloat(), r, HC.SURFACE)
        box.set(px(0.5f), px(0.5f), width - px(0.5f), height - px(0.5f))
        canvas.drawRoundRect(box, r, r, stroke)
        canvas.drawText(TEXT, px(20f), centered(0f, 48f, words), words)
        // 18 の枠に右向きの矢印
        val l = width - px(16f) - px(18f)
        val t = (height - px(18f)) / 2f
        path.reset()
        path.moveTo(l + px(3f), t + px(9f)); path.lineTo(l + px(15f), t + px(9f))
        path.moveTo(l + px(10f), t + px(4f)); path.lineTo(l + px(15f), t + px(9f)); path.lineTo(l + px(10f), t + px(14f))
        canvas.drawPath(path, arrow)
    }

    companion object {
        const val TEXT = "Health Connect の読み取りを許可する"
    }
}

private fun stageHeight(s: SleepStage) = when (s) {
    SleepStage.DEEP -> 12f
    SleepStage.REM -> 8f
    SleepStage.LIGHT -> 5f
    SleepStage.AWAKE -> 2f
}

private fun stageColor(s: SleepStage) = when (s) {
    SleepStage.DEEP -> HC.INK
    SleepStage.REM -> HC.REM
    SleepStage.LIGHT, SleepStage.AWAKE -> HC.LIGHT
}

/** 睡眠：ラベル → 数字（6H42M）→ 段階の帯 → 凡例 */
private class SleepBlock(context: Context) : Block(context) {
    private val big = digits(70f)
    private val none = digits(70f, HC.NODATA)
    private val unit = text(mono, 12f, 0.12f, HC.INK_2)
    private val legendName = text(mono, 10f, 0.1f, HC.INK_2)
    private val legendValue = text(mono, 10f, 0f, HC.INK)
    private val names = mapOf(SleepStage.DEEP to "DEEP", SleepStage.REM to "REM", SleepStage.LIGHT to "LIGHT", SleepStage.AWAKE to "AWAKE")

    override fun onDraw(canvas: Canvas) {
        val v = view ?: return
        val s = v.shown.sleep
        if (s != null) canvas.labelRow("SLEEP", HealthText.sleepRange(s) to labelValue) else canvas.labelRow("SLEEP", "NO RECORD" to label)

        val baseline = px(46f + 49f)
        val (h, m) = s?.let { HealthText.hoursMinutes(Sleep.total(it)) } ?: ("--" to "--")
        val num = if (s != null) big else none
        var x = canvas.chain(left0, baseline, h to num)
        x = canvas.chain(x + px(6f), baseline, "H" to unit)
        x = canvas.chain(x + px(10f), baseline, m to num)
        canvas.chain(x + px(6f), baseline, "M" to unit)

        // 帯（372 × 12）。下端をそろえ、基線を y 11 に引く
        val band = baseline + px(20f)
        val w = right0 - left0
        canvas.line(left0, band + px(11f), right0, HC.BASE)
        s?.let { Sleep.bars(it, w / d) }?.forEach { b ->
            val l = left0 + px(b.x)
            val r = l + px(b.width)
            val t = band + px(12f - stageHeight(b.stage))
            val bottom = band + px(12f)
            canvas.roundRect(l - px(1f), t - px(1f), r + px(1f), bottom + px(1f), px(2f), HC.OUTLINE)
            canvas.roundRect(l, t, r, bottom, px(1f), stageColor(b.stage))
        }

        // 凡例：4等分した列に 見本・名前・時間
        val top = band + px(24f)
        val col = w / 4f
        val base = centered(top, 12f, legendName)
        val durations = s?.let { Sleep.durations(it) }
        SleepStage.entries.forEachIndexed { i, st ->
            val l = left0 + col * i
            canvas.roundRect(l, top + px(12f - stageHeight(st)), l + px(8f), top + px(12f), px(1f), stageColor(st))
            val value = durations?.get(st)?.let { HealthText.hm(it) } ?: "-:--"
            val after = canvas.chain(l + px(8f + 6f), base, names.getValue(st) to legendName)
            canvas.drawText(value, after + px(6f), base, legendValue)
        }
    }
}

/** 心拍：ラベル → 最新の bpm → 今日のドットマトリクス（48 列 × 10 段）→ 目盛り */
private class HeartBlock(context: Context) : Block(context) {
    private val big = digits(70f)
    private val none = digits(70f, HC.NODATA)
    private val unit = text(mono, 12f, 0.12f, HC.INK_2)
    private val tick = text(mono, 10f, 0f, HC.INK_2)

    override fun onDraw(canvas: Canvas) {
        val v = view ?: return
        val data = v.shown
        val resting = data.restingBpm?.toString() ?: "--"
        canvas.labelRow("HEART RATE", "RESTING " to label, resting to labelValue)

        val baseline = px(46f + 49f)
        val latest = HeartGrid.latest(data.heart)
        val x = canvas.chain(left0, baseline, (latest?.toString() ?: "--") to (if (latest != null) big else none))
        canvas.chain(x + px(10f), baseline, "BPM" to unit)

        val top = baseline + px(22f)
        val day = v.now.toLocalDate()
        val dots = HeartGrid.dots(HeartGrid.buckets(data.heart, day), HeartGrid.column(v.now), v.stale)
        for (col in 0 until HeartGrid.COLUMNS) for (row in 0 until HeartGrid.ROWS) {
            canvas.dot(left0 + px(col * 7.75f + 2f), top + px((9 - row) * 7.75f + 2f), 4f, dots[col][row])
        }

        val tickBase = centered(top + px(74f + 8f), 12f, tick)
        listOf("00" to 0f, "06" to 93f, "12" to 186f, "18" to 279f).forEach { (s, at) -> canvas.drawText(s, left0 + px(at), tickBase, tick) }
        canvas.drawText("24", left0 + px(368f) - tick.measureText("24"), tickBase, tick)
    }
}

/** 歩数・距離・カロリー：ラベル → 数字の行 → 目標までの進み具合（40 個） */
private class StepsBlock(context: Context) : Block(context) {
    private val big = digits(42f)
    private val bigNone = digits(42f, HC.NODATA)
    private val small = digits(28f)
    private val smallNone = digits(28f, HC.NODATA)
    private val unit = text(mono, 10f, 0.08f, HC.INK_2)
    private val smallLabel = text(mono, 10f, 0.16f, HC.INK_2)

    override fun onDraw(canvas: Canvas) {
        val v = view ?: return
        val data = v.shown
        val steps = data.steps
        val pct = steps?.let { "${StepsProgress.percent(it, v.stepGoal)}%" } ?: "--%"
        canvas.labelRow("STEPS", pct to labelValue, " OF ${HealthText.goal(v.stepGoal)}" to label)

        // 数字の行（46–88）。左右とも下端をそろえる
        val bottom = px(46f + 42f)
        canvas.chain(left0, bottom, (steps?.let { HealthText.steps(it) } ?: "--") to (if (steps != null) big else bigNone))
        val kcal = data.activeKcal?.let { HealthText.kcal(it) }
        val km = data.distanceMeters?.let { HealthText.km(it) }
        val calWidth = column(canvas, right0, bottom, "CALORIES", kcal, "KCAL", measureOnly = true)
        column(canvas, right0 - calWidth, bottom, "CALORIES", kcal, "KCAL")
        val distWidth = column(canvas, 0f, bottom, "DISTANCE", km, "KM", measureOnly = true)
        column(canvas, right0 - calWidth - px(24f) - distWidth, bottom, "DISTANCE", km, "KM")

        val dots = steps?.let { StepsProgress.dots(it, v.stepGoal, v.stale) } ?: List(StepsProgress.DOTS) { Dot.DIM }
        val cy = bottom + px(20f + 3f)
        dots.forEachIndexed { i, dot -> canvas.dot(left0 + px(i * 366f / 39f + 3f), cy, 6f, dot) }
    }

    /** 小ラベル → 10 → 数字＋単位。左端を x に置き、幅を返す */
    private fun column(canvas: Canvas, x: Float, bottom: Float, name: String, value: String?, unitText: String, measureOnly: Boolean = false): Float {
        val num = value ?: "--"
        val p = if (value != null) small else smallNone
        val w = maxOf(smallLabel.measureText(name), p.measureText(num) + px(4f) + unit.measureText(unitText))
        if (measureOnly) return w
        val digitTop = bottom - px(28f * 0.7f)
        canvas.drawText(name, x, digitTop - px(10f) - smallLabel.fontMetrics.descent, smallLabel)
        val after = canvas.chain(x, bottom, num to p)
        canvas.drawText(unitText, after + px(4f), bottom, unit)
        return w
    }
}

/** 血中酸素：ラベル → 最新値と、今日の範囲（90〜100% の 11 個）と目盛り */
private class SpO2Block(context: Context) : Block(context) {
    private val big = digits(42f)
    private val none = digits(42f, HC.NODATA)
    private val unit = text(mono, 12f, 0.12f, HC.INK_2)
    private val tick = text(mono, 10f, 0f, HC.INK_2)

    override fun onDraw(canvas: Canvas) {
        val v = view ?: return
        val s = v.shown.spo2
        if (s != null) canvas.labelRow("SPO2", "TODAY " to label, "${s.min}–${s.max}" to labelValue) else canvas.labelRow("SPO2", "NO DATA" to label)

        val bottom = px(46f + 29f)
        val x = canvas.chain(left0, bottom, (s?.latest?.toString() ?: "--") to (if (s != null) big else none))
        canvas.chain(x + px(6f), bottom, "%" to unit)

        // 右：範囲のドット（幅 136）と、その 8 下に目盛り。下端をそろえる
        val l = right0 - px(136f)
        val tickTop = bottom - px(12f)
        val cy = tickTop - px(8f) - px(3f)
        val dots = s?.let { SpO2.dots(it, v.stale) } ?: List(SpO2.DOTS) { Dot.DIM }
        dots.forEachIndexed { i, dot -> canvas.dot(l + px(i * 13f + 3f), cy, 6f, dot) }
        val base = centered(tickTop, 12f, tick)
        canvas.drawText("90", l, base, tick)
        canvas.drawText("100", right0 - tick.measureText("100"), base, tick)
    }
}
