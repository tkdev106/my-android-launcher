package io.github.tkdev106.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.roundToInt

object HomeLayout {
    /** ページの下にあけるページ点とドックの分（ページ点 16 + 8 + ドック 52 + 下 16 と、その上の間 12） */
    const val BOTTOM_BAR = 104
}

/**
 * ホームのページを横に並べ、横のスワイプでめくる。壁紙は動かさない（docs/spec.md「見た目」）。
 * 子は左から 1ページ目・2ページ目。scrollX で動かすので、GestureLayer の当たり判定（scrollX を足して見る）がそのまま効く。
 */
class HomePager(context: Context, private val onPageChanged: (Int) -> Unit) : ViewGroup(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 4
    private var downX = 0f
    private var downY = 0f
    private var startScroll = 0
    private var dragging = false
    private var velocity: VelocityTracker? = null
    private var animator: ValueAnimator? = null

    var page = 0
        private set

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        for (i in 0 until childCount) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        for (i in 0 until childCount) getChildAt(i).layout(i * w, 0, (i + 1) * w, b - t)
        if (animator == null && !dragging) scrollTo(page * w, 0)
    }

    fun show(target: Int, animate: Boolean) {
        val p = target.coerceIn(0, childCount - 1)
        val changed = p != page
        page = p
        animator?.cancel()
        if (animate && width > 0) {
            animator = ValueAnimator.ofInt(scrollX, p * width).apply {
                duration = 220
                addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { animator = null }
                })
                start()
            }
        } else {
            scrollTo(p * width, 0)
        }
        if (changed) onPageChanged(p)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        track(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(ev)
            MotionEvent.ACTION_MOVE -> if (!dragging && ev.pointerCount == 1) {
                val dx = abs(ev.x - downX)
                if (dx > slop && dx > abs(ev.y - downY) * 1.5f) dragging = true
            }
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked != MotionEvent.ACTION_DOWN) track(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(ev)
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(ev.x - downX) > slop && abs(ev.x - downX) > abs(ev.y - downY) * 1.5f) dragging = true
                if (dragging) scrollTo((startScroll - (ev.x - downX)).roundToInt().coerceIn(0, (childCount - 1) * width), 0)
            }
            MotionEvent.ACTION_UP -> settle(fling = true)
            MotionEvent.ACTION_CANCEL -> settle(fling = false)
        }
        // 何も無い所から始まった横の動きも拾うため、押した時点で受け取る
        return true
    }

    private fun begin(ev: MotionEvent) {
        downX = ev.x
        downY = ev.y
        dragging = false
        animator?.cancel()
        animator = null
        startScroll = scrollX
        velocity?.recycle()
        velocity = VelocityTracker.obtain().also { it.addMovement(ev) }
    }

    private fun track(ev: MotionEvent) {
        velocity?.addMovement(ev)
    }

    /** 指を離したら、速く払ったならその向き、そうでなければ近いほうのページに寄せる */
    private fun settle(fling: Boolean) {
        if (width == 0) return
        val v = velocity?.let { it.computeCurrentVelocity(1000); it.xVelocity } ?: 0f
        velocity?.recycle()
        velocity = null
        val wasDragging = dragging
        dragging = false
        if (!wasDragging && scrollX == page * width) return
        val target = when {
            fling && v < -minFling -> page + 1
            fling && v > minFling -> page - 1
            else -> (scrollX.toFloat() / width).roundToInt()
        }
        show(target, animate = true)
    }

    override fun canScrollHorizontally(direction: Int): Boolean = if (direction > 0) page < childCount - 1 else page > 0
}
