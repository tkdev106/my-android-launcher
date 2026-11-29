package io.github.tkdev106.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class DotGlyphsTest {
    private val drawn = "0123456789-,."

    @Test
    fun `数字と記号はどれもドットで描ける`() {
        drawn.forEach { assertTrue("$it", DotGlyphs.dots(it).isNotEmpty()) }
    }

    @Test
    fun `描けない字はドットを置かない`() {
        assertFalse(DotGlyphs.supports('A'))
        assertTrue(DotGlyphs.dots('A').isEmpty())
    }

    @Test
    fun `1字の中でドットが同じ所に重ならない`() {
        drawn.forEach { c ->
            val d = DotGlyphs.dots(c)
            for (i in d.indices) for (j in i + 1 until d.size) {
                assertTrue("$c", hypot(d[i].x - d[j].x, d[i].y - d[j].y) >= DotGlyphs.DIAMETER * 0.9f)
            }
        }
    }

    @Test
    fun `数字のドットは字の幅と高さの中に収まる`() {
        "0123456789".forEach { c ->
            DotGlyphs.dots(c).forEach {
                assertTrue("$c", it.x in 0f..DotGlyphs.WIDTH && it.y in 0f..DotGlyphs.HEIGHT)
            }
        }
    }

    @Test
    fun `横棒は字の幅より短く、2つ並べても間があく`() {
        val dots = DotGlyphs.layout("--").sortedBy { it.x }
        val gaps = dots.zipWithNext { a, b -> b.x - a.x }
        assertTrue(gaps.max() > DotGlyphs.SPACING * 2)
    }

    @Test
    fun `文字列の幅は字の幅と字の間の合計`() {
        assertEquals(DotGlyphs.WIDTH * 2 + DotGlyphs.GAP, DotGlyphs.width("42"), 0.001f)
        assertEquals(0f, DotGlyphs.width(""), 0.001f)
    }

    @Test
    fun `カンマは前の数字に寄せ、後ろの数字とのあいだのほうを広くする`() {
        val dots = DotGlyphs.layout("1,2")
        val comma = DotGlyphs.layout("1,").drop(DotGlyphs.dots('1').size)
        val before = comma.minOf { it.x } - DotGlyphs.dots('1').maxOf { it.x }
        val after = dots.drop(DotGlyphs.layout("1,").size).minOf { it.x } - comma.maxOf { it.x }
        assertTrue(before < after)
    }

    @Test
    fun `2字目は1字目の幅と字の間だけ右に置く`() {
        val one = DotGlyphs.dots('1')
        val laid = DotGlyphs.layout("11")
        assertEquals(one.size * 2, laid.size)
        assertEquals(one[0].x + DotGlyphs.WIDTH + DotGlyphs.GAP, laid[one.size].x, 0.001f)
    }
}
