package com.moyue.reader.reader

import android.graphics.PointF
import android.text.StaticLayout
import kotlin.math.hypot

/**
 * 划词命中测试：根坐标 ↔ 章节内字符偏移。纯换算，不依赖 Compose。
 *
 * ReaderScreen 在每个手势事件里现取「此刻落在屏幕上的页面」交给这里，不在组合阶段缓存
 * 页码或滚动位置。两个历史缺陷的根因分别是：
 *  - 滚动模式下页面被卷走一部分时，没有计入这部分像素，选区落在手指上方若干行；
 *  - 翻页模式下按手势闭包创建时捕获的页码取页，翻页后仍用旧页码换算。
 */
internal object SelectionGeometry {

    /** 列表的一个可见项（滚动模式下 LazyColumn 的 item）：offset 为顶边相对视口顶的像素，可为负 */
    class VisibleItem(val key: Any?, val offset: Int, val size: Int)

    /** 一个已排版的页面及其在根坐标中的位置：layout 的 (0,0) 落在 (originX, originY) */
    class PlacedPage(
        val page: PaginationEngine.Page,
        val layout: StaticLayout,
        val originX: Float,
        val originY: Float,
        /** 页面在屏幕上可落点的高度：滚动模式为列表项高度，翻页模式为正文区高度（不小于文字实际高度） */
        val boxHeight: Int
    )

    /** 命中结果：字符边界所在的页（章节内偏移） */
    class Hit(val boundary: Int, val page: PlacedPage)

    /** 翻页模式：Pager 当前停稳的那一页 */
    fun singlePage(
        pages: List<PaginationEngine.Page>,
        pageIdx: Int,
        layouts: Map<Int, StaticLayout>,
        padX: Float,
        padY: Float,
        boxHeight: Int
    ): List<PlacedPage> {
        val page = pages.getOrNull(pageIdx) ?: return emptyList()
        val layout = layouts[page.start] ?: return emptyList()
        return listOf(PlacedPage(page, layout, padX, padY, boxHeight))
    }

    /** 滚动模式：视口内可见的页面。key 不是页下标（Int）的项是章节按钮等，跳过 */
    fun visiblePages(
        pages: List<PaginationEngine.Page>,
        layouts: Map<Int, StaticLayout>,
        items: List<VisibleItem>,
        padX: Float,
        padY: Float
    ): List<PlacedPage> = items.mapNotNull { item ->
        val idx = item.key as? Int ?: return@mapNotNull null
        val page = pages.getOrNull(idx) ?: return@mapNotNull null
        val layout = layouts[page.start] ?: return@mapNotNull null
        PlacedPage(page, layout, padX, padY + item.offset, item.size)
    }

    /**
     * 根坐标 → 字符边界（章节内偏移）。
     *
     * [requireText] 为 true（长按）：必须按在文字上才算命中，落在页面留白、章节按钮上返回 null；
     * 为 false（拖动手柄）：手指越出文字时钳制到最近的一页的页首/页尾，选区不会因手指滑出而中断；
     * 并且行的下边界归这一行——手柄锚点在行底，不这样的话按住把手横向一拖就落到下一行。
     */
    fun hit(placed: List<PlacedPage>, x: Float, y: Float, requireText: Boolean): Hit? {
        if (placed.isEmpty()) return null
        val pp = placed.firstOrNull { y >= it.originY && y < it.originY + it.boxHeight }
            ?: return if (requireText) null else clampToNearest(placed, y)
        val localX = x - pp.originX
        val localY = (y - pp.originY - if (requireText) 0f else 1f).toInt()
        val textBottom = pp.layout.height
        val textRight = pp.layout.width.toFloat()
        if (requireText && (localX < 0f || localX > textRight || localY < 0 || localY >= textBottom)) {
            return null
        }
        val line = pp.layout.getLineForVertical(localY.coerceIn(0, (textBottom - 1).coerceAtLeast(0)))
        val local = pp.layout.getOffsetForHorizontal(line, localX.coerceIn(0f, textRight))
        return Hit(local.coerceIn(0, pp.layout.text.length) + pp.page.start, pp)
    }

    /**
     * 拖动时手指不在任何页上：取垂直方向最近的那一页——整页都在手指下方的取页首，
     * 整页都在手指上方的取页尾。手指滑进顶部「上一章」按钮、底部页脚时选区因此不会中断。
     */
    private fun clampToNearest(placed: List<PlacedPage>, y: Float): Hit? {
        var above: PlacedPage? = null
        var below: PlacedPage? = null
        for (pp in placed) {
            // 列表项自上而下排列：手指下方的第一页最近，手指上方的最后一页最近
            if (y < pp.originY) {
                if (above == null) above = pp
            } else if (y >= pp.originY + pp.boxHeight) {
                below = pp
            }
        }
        val dAbove = above?.let { it.originY - y }
        val dBelow = below?.let { y - (it.originY + it.boxHeight) }
        return when {
            dAbove == null && dBelow == null -> null
            dAbove != null && (dBelow == null || dAbove < dBelow) -> Hit(above!!.page.start, above)
            else -> Hit(below!!.page.start + below.layout.text.length, below)
        }
    }

    /**
     * 选区手柄的锚点（layout 局部坐标）。
     *
     * 终点的 offset 是「选中末字之后」的字符边界。当选区恰好在某一行的行尾结束时，这个边界同时
     * 也是下一行的行首，getLineForOffset 会把它算进下一行，终点手柄就会画到下一行开头。
     * 所以边界落在行首时，终点手柄改画在上一行的行尾。
     */
    fun handlePoint(layout: StaticLayout, localOffset: Int, isEnd: Boolean): PointF {
        val off = localOffset.coerceIn(0, layout.text.length)
        var line = layout.getLineForOffset(off)
        val x = if (isEnd && line > 0 && layout.getLineStart(line) == off) {
            line--
            layout.getLineRight(line)
        } else {
            layout.getPrimaryHorizontal(off)
        }
        return PointF(x, layout.getLineBottom(line).toFloat())
    }

    /** 手指按中的手柄：哪一个（0=起点 1=终点）及其锚点在根坐标中的位置 */
    class HandleHit(val which: Int, val x: Float, val y: Float)

    /** 手指处的选区手柄；不在任何手柄 [radius] 像素内返回 null。两端都够得着时取更近的 */
    fun handleAt(
        placed: List<PlacedPage>,
        sel: IntRange?,
        x: Float,
        y: Float,
        radius: Float
    ): HandleHit? {
        if (sel == null) return null
        var best: HandleHit? = null
        var bestDist = radius
        fun consider(p: PointF, pp: PlacedPage, which: Int) {
            val d = hypot(x - (pp.originX + p.x), y - (pp.originY + p.y))
            if (d < bestDist) {
                bestDist = d
                best = HandleHit(which, pp.originX + p.x, pp.originY + p.y)
            }
        }
        for (pp in placed) {
            val len = pp.layout.text.length
            if (sel.first - pp.page.start in 0 until len) {
                consider(handlePoint(pp.layout, sel.first - pp.page.start, isEnd = false), pp, 0)
            }
            if (sel.last - pp.page.start in 0 until len) {
                consider(handlePoint(pp.layout, sel.last + 1 - pp.page.start, isEnd = true), pp, 1)
            }
        }
        return best
    }

    /** 与页区间 [from, to) 有交集的选区（章节内绝对区间），否则 null */
    fun selectionOnPage(from: Int, to: Int, sel: IntRange?): IntRange? =
        sel?.takeIf { it.first < to && it.last >= from }
}
