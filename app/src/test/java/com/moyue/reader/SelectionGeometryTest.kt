package com.moyue.reader

import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.moyue.reader.reader.PaginationEngine
import com.moyue.reader.reader.SelectionGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * 划词命中换算的回归测试（真实文字度量，不依赖 Compose）。
 *
 * 用户反馈「长按文本，选区出现在上面几行」。根因：滚动模式下页面只露出一部分时，
 * 换算没有计入页面被卷走的像素，命中的位置比手指高出一截——偏移量恰为页内滚动量。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SelectionGeometryTest {

    private val textSizePx = 20f
    private val width = 300
    private val padX = 16f
    private val padY = 12f

    /** 与 StaticLayout 渲染（StaticPage）完全相同的排版参数 */
    private fun layout(text: String): StaticLayout = StaticLayout.Builder
        .obtain(text, 0, text.length, TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = textSizePx }, width)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(0f, 1.5f)
        .setIncludePad(false)
        .build()

    /** 每行一条、互不相同的短句：「行0001。」占 6 个字符，加换行每行 7 个字符 */
    private val lines = (1..40).map { String.format(Locale.ROOT, "行%04d。", it) }
    private val text = lines.joinToString("\n")
    private fun lineStart(k: Int) = k * 7
    private fun lineCenter(l: StaticLayout, k: Int) = (l.getLineTop(k) + l.getLineBottom(k)) / 2f

    @Test
    fun scrolledPage_touchMapsToTheLineUnderTheFinger() {
        val lay = layout(text)
        assertEquals("夹具前提：每条短句独占一行", lines.size, lay.lineCount)

        // 滚动模式：第 0 页被向上卷走 93 像素——它的顶边在正文区顶边上方 93px
        val scrolled = SelectionGeometry.visiblePages(
            listOf(PaginationEngine.Page(0, text.length)), mapOf(0 to lay),
            listOf(SelectionGeometry.VisibleItem(0, -93, 600)), padX, padY
        )
        // 一页 600px 高只放得下十几行，取页面高度内的几行验证
        for (k in intArrayOf(0, 1, 5, 12, 16)) {
            val y = padY - 93f + lineCenter(lay, k)
            val hit = SelectionGeometry.hit(scrolled, padX + 5f, y, requireText = true)
            assertNotNull("第 $k 行应命中", hit)
            // 按在行首左侧 → 命中该行第一个字符之前的边界
            assertEquals("按在第 $k 行", lineStart(k), hit!!.boundary)
        }
        // 对照：同样的手指位置，若不计入卷走的 93px（旧实现），会落到别的行
        val unscrolled = SelectionGeometry.visiblePages(
            listOf(PaginationEngine.Page(0, text.length)), mapOf(0 to lay),
            listOf(SelectionGeometry.VisibleItem(0, 0, 600)), padX, padY
        )
        val old = SelectionGeometry.hit(unscrolled, padX + 5f, padY - 93f + lineCenter(lay, 5), true)!!
        val oldLine = lay.getLineForVertical((lineCenter(lay, 5) - 93f).toInt())
        assertNotEquals("夹具前提：旧算法确实会算到别的行", 5, oldLine)
        assertEquals(lineStart(oldLine), old.boundary)
    }

    @Test
    fun partiallyVisibleHeaderButton_pageBelowItIsHitAndTheButtonItselfIsNot() {
        // 「上一章」按钮还露着下半截（底边在正文区顶边下方 30px），第 0 页紧随其后
        val lay = layout(text)
        val pages = SelectionGeometry.visiblePages(
            listOf(PaginationEngine.Page(0, text.length)), mapOf(0 to lay),
            listOf(
                SelectionGeometry.VisibleItem("prev", -50, 80),
                SelectionGeometry.VisibleItem(0, 30, 600)
            ),
            padX, padY
        )
        assertEquals(
            lineStart(0),
            SelectionGeometry.hit(pages, padX + 5f, padY + 30f + lineCenter(lay, 0), true)!!.boundary
        )
        assertEquals(
            lineStart(7),
            SelectionGeometry.hit(pages, padX + 5f, padY + 30f + lineCenter(lay, 7), true)!!.boundary
        )
        // 按在按钮上：不是文字，不选
        assertNull(SelectionGeometry.hit(pages, padX + 100f, padY + 10f, true))
    }

    @Test
    fun longPressOnBlankAreaOrMarginReturnsNull_andDragClampsInstead() {
        // 短页只有 3 行，列表项仍占满整页高度
        val short = layout(lines.take(3).joinToString("\n"))
        val placed = SelectionGeometry.visiblePages(
            listOf(PaginationEngine.Page(0, 20)), mapOf(0 to short),
            listOf(SelectionGeometry.VisibleItem(0, 0, 600)), padX, padY
        )
        // 长按：文字下方的留白、左右边距都不算按在文字上
        assertNull(SelectionGeometry.hit(placed, padX + 5f, padY + short.height + 40f, true))
        assertNull(SelectionGeometry.hit(placed, padX - 5f, padY + 10f, true))
        assertNull(SelectionGeometry.hit(placed, padX + width + 30f, padY + 10f, true))
        // 拖动手柄到同样位置：钳制到最近的首/末字符，选区不中断
        assertEquals(lineStart(0), SelectionGeometry.hit(placed, padX - 5f, padY + 10f, false)!!.boundary)
        // 行尾：末字之后（含/不含换行符都算行尾）
        val rightEdge = SelectionGeometry.hit(placed, padX + width + 30f, padY + 10f, false)!!.boundary
        assertTrue("应钳制到第 1 行行尾，实际 $rightEdge", rightEdge == lineStart(1) || rightEdge == lineStart(1) - 1)
        assertEquals(lineStart(2), SelectionGeometry.hit(placed, padX + 5f, padY + short.height + 40f, false)!!.boundary)
        assertEquals(
            20,
            SelectionGeometry.hit(placed, padX + width + 30f, padY + short.height + 40f, false)!!.boundary
        )
    }

    @Test
    fun dragOutsideEveryVisiblePageClampsToNearestPageEdge() {
        val a = PaginationEngine.Page(0, lineStart(20))
        val b = PaginationEngine.Page(lineStart(20), text.length)
        val la = layout(text.substring(0, a.end))
        val lb = layout(text.substring(b.start))
        val placed = SelectionGeometry.visiblePages(
            listOf(a, b), mapOf(0 to la, b.start to lb),
            listOf(
                SelectionGeometry.VisibleItem(0, -200, 600),
                SelectionGeometry.VisibleItem(1, 400, 600)
            ),
            padX, padY
        )
        // 手指滑到正文区上方（所有页之下方）→ 最上面那页的页首
        assertEquals(a.start, SelectionGeometry.hit(placed, padX + 5f, padY - 250f, false)!!.boundary)
        // 长按同样位置：不在任何页上，不选
        assertNull(SelectionGeometry.hit(placed, padX + 5f, padY - 250f, true))
        // 手指滑到正文区下方（所有页之上方）→ 最下面那页的页尾
        assertEquals(
            b.start + lb.text.length,
            SelectionGeometry.hit(placed, padX + 5f, padY + 400f + 600f + 30f, false)!!.boundary
        )
    }

    @Test
    fun dragOverThePrevChapterButtonClampsToTheFirstPagesStart() {
        // 顶部还露着「上一章」按钮，手指拖到按钮上：选区钳制到其下那一页的页首
        val lay = layout(text)
        val placed = SelectionGeometry.visiblePages(
            listOf(PaginationEngine.Page(0, text.length)), mapOf(0 to lay),
            listOf(
                SelectionGeometry.VisibleItem("prev", -50, 80),
                SelectionGeometry.VisibleItem(0, 30, 600)
            ),
            padX, padY
        )
        assertEquals(0, SelectionGeometry.hit(placed, padX + 100f, padY + 10f, false)!!.boundary)
    }

    @Test
    fun pageMode_usesThePageThePagerIsOn() {
        // 翻页模式：Pager 停在第 3 页（下标 3）时，长按必须落在该页的文字上。
        // 旧实现按手势闭包创建时捕获的页码取页，翻页后仍用旧页码
        val perPage = lineStart(10)
        val pages = (0 until 4).map {
            PaginationEngine.Page(it * perPage, minOf((it + 1) * perPage, text.length))
        }
        val layouts = pages.associate { it.start to layout(text.substring(it.start, it.end)) }
        val current = pages[3]
        val placed = SelectionGeometry.singlePage(pages, pageIdx = 3, layouts, padX, padY, boxHeight = 600)

        val hit = SelectionGeometry.hit(placed, padX + 5f, padY + lineCenter(layouts[current.start]!!, 2), true)!!
        assertEquals(current.start + lineStart(2), hit.boundary)
        assertTrue(hit.boundary in current.start until current.end)
        // 拖动时手指滑到正文区下方（页脚）：钳制到本页末尾
        assertEquals(current.end, SelectionGeometry.hit(placed, padX + 5f, padY + 650f, false)!!.boundary)
    }

    @Test
    fun endHandleAtLineStartIsPlacedAtTheEndOfThePreviousLine() {
        // 选区恰好在第 1 行（下标 0）的行尾结束：末字之后的边界同时是下一行的行首。
        // 终点手柄必须画在这一行的行尾，而不是跳到下一行开头
        val lay = layout(text)
        val end = SelectionGeometry.handlePoint(lay, lineStart(1), isEnd = true)
        assertEquals(lay.getLineBottom(0).toFloat(), end.y, 0.01f)
        assertEquals(lay.getLineRight(0), end.x, 0.5f)
        assertNotEquals(0f, end.x, 0.5f)
        // 起点手柄在同一位置：就在该行的行首
        val start = SelectionGeometry.handlePoint(lay, lineStart(1), isEnd = false)
        assertEquals(lay.getLineBottom(1).toFloat(), start.y, 0.01f)
        assertEquals(0f, start.x, 0.5f)
    }

    @Test
    fun endHandleAtSoftWrapIsPlacedAtTheRightEdge() {
        // 自动折行处同理：选区结束在第 1 行最后一个字之后
        val para = "春眠不觉晓，处处闻啼鸟。夜来风雨声，花落知多少。"
        val lay = layout(para)
        assertTrue("夹具前提：这段话应折成多行", lay.lineCount > 1)
        val wrap = lay.getLineStart(1)
        val end = SelectionGeometry.handlePoint(lay, wrap, isEnd = true)
        assertEquals(lay.getLineBottom(0).toFloat(), end.y, 0.01f)
        assertEquals(lay.getLineRight(0), end.x, 0.5f)
        assertTrue("手柄应靠近右边缘，实际 x=${end.x}", end.x > width - 25f)
    }

    @Test
    fun handleAtFindsTheNearestHandleAcrossPages() {
        // 选区从第 1 页末尾延伸到第 2 页开头：起点手柄在第 1 页，终点手柄在第 2 页
        val a = PaginationEngine.Page(0, lineStart(20))
        val b = PaginationEngine.Page(lineStart(20), text.length)
        val la = layout(text.substring(0, a.end))
        val lb = layout(text.substring(b.start))
        val selStart = a.end - 3
        val sel = selStart..(b.start + 4)
        val placed = SelectionGeometry.visiblePages(
            listOf(a, b), mapOf(0 to la, b.start to lb),
            listOf(
                SelectionGeometry.VisibleItem(0, -500, 600),
                SelectionGeometry.VisibleItem(1, 100, 600)
            ),
            padX, padY
        )
        val pStart = SelectionGeometry.handlePoint(la, selStart, isEnd = false)
        val pEnd = SelectionGeometry.handlePoint(lb, 5, isEnd = true)
        val startOnScreen = Offset(padX + pStart.x, padY - 500f + pStart.y)
        val endOnScreen = Offset(padX + pEnd.x, padY + 100f + pEnd.y)

        val startHit = SelectionGeometry.handleAt(placed, sel, startOnScreen.x, startOnScreen.y, 40f)!!
        assertEquals(0, startHit.which)
        val endHit = SelectionGeometry.handleAt(placed, sel, endOnScreen.x, endOnScreen.y, 40f)!!
        assertEquals(1, endHit.which)
        // 命中结果带回锚点位置（拖动时据此保持「锚点跟随手指」）
        assertEquals(startOnScreen.x, startHit.x, 0.01f)
        assertEquals(startOnScreen.y, startHit.y, 0.01f)
        assertEquals(endOnScreen.x, endHit.x, 0.01f)
        assertEquals(endOnScreen.y, endHit.y, 0.01f)
        // 按在选区中间：不是手柄
        assertNull(SelectionGeometry.handleAt(placed, sel, padX + 150f, padY + 300f, 40f))
        // 离手柄太远 / 没有选区：都不是
        assertNull(SelectionGeometry.handleAt(placed, sel, startOnScreen.x + 200f, startOnScreen.y, 40f))
        assertNull(SelectionGeometry.handleAt(placed, null, endOnScreen.x, endOnScreen.y, 40f))
    }

    @Test
    fun dragHitAtALineBottomBelongsToThatLine() {
        // 手柄锚点在行底。拖动换算按这个高度取行时必须仍是这一行，而不是它下面的下一行
        val lay = layout(text)
        val placed = SelectionGeometry.visiblePages(
            listOf(PaginationEngine.Page(0, text.length)), mapOf(0 to lay),
            listOf(SelectionGeometry.VisibleItem(0, 0, 600)), padX, padY
        )
        val bottomOfLine8 = padY + lay.getLineBottom(8)
        val onLine8 = SelectionGeometry.hit(placed, padX + 45f, bottomOfLine8, false)!!.boundary
        assertTrue("行底应属于这一行，实际边界 $onLine8", onLine8 in lineStart(8)..lineStart(8) + 6)
        // 手指下移一整行：才是下一行
        val bottomOfLine9 = padY + lay.getLineBottom(9)
        val onLine9 = SelectionGeometry.hit(placed, padX + 45f, bottomOfLine9, false)!!.boundary
        assertTrue("下一行的行底应属于下一行，实际边界 $onLine9", onLine9 in lineStart(9)..lineStart(9) + 6)
    }

    @Test
    fun selectionOnPage_onlyWhenItOverlapsThePage() {
        assertNull(SelectionGeometry.selectionOnPage(0, 100, 100..120)) // 选区从下一页才开始
        assertNull(SelectionGeometry.selectionOnPage(0, 100, 150..160))
        assertNotNull(SelectionGeometry.selectionOnPage(0, 100, 99..120)) // 跨页
        assertNotNull(SelectionGeometry.selectionOnPage(0, 100, 0..0))
    }

    @Test
    fun visiblePagesSkipsNonPageItemsAndPagesWithoutLayout() {
        val lay = layout(text)
        val pages = listOf(PaginationEngine.Page(0, 100), PaginationEngine.Page(100, 200))
        val placed = SelectionGeometry.visiblePages(
            pages, mapOf(0 to lay),   // 第 1 页尚无布局
            listOf(
                SelectionGeometry.VisibleItem("prev", -50, 80),
                SelectionGeometry.VisibleItem(0, 30, 600),
                SelectionGeometry.VisibleItem(1, 630, 600),
                SelectionGeometry.VisibleItem("tail", 1230, 100)
            ),
            padX, padY
        )
        assertEquals(1, placed.size)
        assertEquals(0, placed[0].page.start)
        assertEquals(padX, placed[0].originX, 0f)
        assertEquals(padY + 30f, placed[0].originY, 0f)
        assertEquals(600, placed[0].boxHeight)
    }

    private data class Offset(val x: Float, val y: Float)
}
