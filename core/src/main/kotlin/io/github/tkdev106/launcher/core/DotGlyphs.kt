package io.github.tkdev106.launcher.core

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** ドット1つの中心。単位は字の高さ（キャップハイト）を 7 としたときの値で、y は下向き */
data class GlyphDot(val x: Float, val y: Float)

/**
 * 2ページ目の数字の字形。字を1本の線（折れ線）で書き、その線に沿ってほぼ接する間隔でドットを並べる。
 * 方眼にドットを置く書体（Doto）だと斜めの線がまばらになって数字が読みにくいので、線に沿って置く形にした。
 * Nothing の書体は使わない（docs/spec.md）。形はこのファイルの折れ線だけで決まる。
 */
object DotGlyphs {
    const val HEIGHT = 7f
    /** 数字1字の幅と、字と字の間 */
    const val WIDTH = 4f
    const val GAP = 1.6f
    /** ドットの中心の間隔。直径はこれより少し小さくして、隣とほぼ接するようにする */
    const val SPACING = 1.0f
    const val DIAMETER = 0.8f

    private val strokes: Map<Char, List<List<Pair<Float, Float>>>> = mapOf(
        '0' to listOf(listOf(1f to 0f, 3f to 0f, 4f to 1f, 4f to 6f, 3f to 7f, 1f to 7f, 0f to 6f, 0f to 1f, 1f to 0f)),
        '1' to listOf(listOf(1f to 1f, 2f to 0f, 2f to 7f), listOf(1f to 7f, 3f to 7f)),
        '2' to listOf(listOf(0f to 1f, 1f to 0f, 3f to 0f, 4f to 1f, 4f to 2.5f, 0f to 7f, 4f to 7f)),
        '3' to listOf(listOf(0f to 0f, 4f to 0f, 2f to 3f, 3f to 3f, 4f to 4f, 4f to 6f, 3f to 7f, 1f to 7f, 0f to 6f)),
        '4' to listOf(listOf(3f to 7f, 3f to 0f, 0f to 4.5f, 4f to 4.5f)),
        '5' to listOf(listOf(4f to 0f, 0f to 0f, 0f to 3f, 3f to 3f, 4f to 4f, 4f to 6f, 3f to 7f, 1f to 7f, 0f to 6f)),
        '6' to listOf(listOf(3.5f to 0f, 1f to 0f, 0f to 1f, 0f to 6f, 1f to 7f, 3f to 7f, 4f to 6f, 4f to 4f, 3f to 3f, 0f to 3f)),
        '7' to listOf(listOf(0f to 0f, 4f to 0f, 4f to 1f, 1f to 4f, 1f to 7f)),
        '8' to listOf(
            listOf(1f to 3f, 0f to 2f, 0f to 1f, 1f to 0f, 3f to 0f, 4f to 1f, 4f to 2f, 3f to 3f, 1f to 3f),
            listOf(1f to 3f, 0f to 4f, 0f to 6f, 1f to 7f, 3f to 7f, 4f to 6f, 4f to 4f, 3f to 3f),
        ),
        // 9 は 6 を180度回した形（同じ曲がり方にそろえる）
        '9' to listOf(listOf(0.5f to 7f, 3f to 7f, 4f to 6f, 4f to 1f, 3f to 0f, 1f to 0f, 0f to 1f, 0f to 3f, 1f to 4f, 4f to 4f)),
        // 「--」が1本の長い線に見えないよう、横棒は字の幅より短くして両側をあける
        '-' to listOf(listOf(0.5f to 3.5f, 3.5f to 3.5f)),
        ',' to listOf(listOf(1f to 6.2f, 1f to 7f, 0.4f to 8f)),
    )

    /** 線でなく固まりで置く字（小数点は 2×2 の点） */
    private val clusters: Map<Char, List<GlyphDot>> = mapOf(
        '.' to listOf(GlyphDot(0.6f, 6.1f), GlyphDot(1.4f, 6.1f), GlyphDot(0.6f, 6.9f), GlyphDot(1.4f, 6.9f)),
    )

    private val narrow = mapOf('.' to 2f, ',' to 1.6f)

    fun supports(c: Char): Boolean = c in strokes || c in clusters

    /** 1字の幅（字の間を含まない） */
    fun width(c: Char): Float = narrow[c] ?: WIDTH

    /** 字の前の間。カンマと小数点は前の数字に寄せる（同じだけあけると後ろの数字にくっついて見える） */
    private fun gapBefore(c: Char): Float = if (c in narrow) GAP * 0.4f else GAP

    /** 文字列の幅。字と字の間をはさむ。描けない字は数字1字分あける */
    fun width(text: String): Float =
        if (text.isEmpty()) 0f else text.sumOf { width(it).toDouble() }.toFloat() + text.drop(1).sumOf { gapBefore(it).toDouble() }.toFloat()

    /** 1字のドット。描けない字は空 */
    fun dots(c: Char): List<GlyphDot> {
        clusters[c]?.let { return it }
        val out = ArrayList<GlyphDot>()
        strokes[c]?.forEach { line ->
            line.zipWithNext().forEach { (a, b) ->
                val len = hypot(b.first - a.first, b.second - a.second)
                val n = max(1, (len / SPACING).roundToInt())
                for (i in 0..n) {
                    val t = i / n.toFloat()
                    add(out, GlyphDot(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t))
                }
            }
        }
        return out
    }

    /** 文字列全体のドット。x は左端から */
    fun layout(text: String): List<GlyphDot> {
        val out = ArrayList<GlyphDot>()
        var x = 0f
        text.forEachIndexed { i, c ->
            if (i > 0) x += gapBefore(c)
            dots(c).forEach { out += GlyphDot(it.x + x, it.y) }
            x += width(c)
        }
        return out
    }

    /** 折れ線の継ぎ目や斜めの線の付け根で、ドットを重ねない（重なると濃い点ができる） */
    private fun add(out: MutableList<GlyphDot>, d: GlyphDot) {
        if (out.none { hypot(it.x - d.x, it.y - d.y) < DIAMETER * 0.95f }) out += d
    }
}
