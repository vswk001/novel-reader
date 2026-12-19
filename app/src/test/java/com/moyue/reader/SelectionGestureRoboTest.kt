package com.moyue.reader

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.SpannableStringBuilder
import android.text.TextPaint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.moyue.reader.data.importer.ChapterParser
import com.moyue.reader.data.importer.TextNormalizer
import com.moyue.reader.data.repo.ReaderPrefs
import com.moyue.reader.data.repo.ReadMode
import com.moyue.reader.di.Graph
import com.moyue.reader.reader.PaginationEngine
import com.moyue.reader.reader.SelectionGeometry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * 划词手势全链路回归（Robolectric 真实应用：书架 → 阅读页 → 长按/拖动 → 工具条「复制」）。
 *
 * 用户反馈两点：长按后选区出现在上面几行；拖动手柄卡顿。判据统一走剪贴板——
 * 选对了哪段文字，复制出来就是哪段。
 *  - 滚动模式：页面被卷走一部分后，长按第 N 行复制到的必须就是第 N 行（旧实现会高好几行）
 *  - 翻页模式：翻页后长按，选中的必须来自屏幕上这一页（旧实现按过期的页码取页）
 *  - 手柄拖动、长按后不抬指继续拖：经过多次移动事件选区仍跟手
 */
// CI 慢 runner 上会因 Compose 测试框架的空闲等待时序缺陷而超时，详见 FlakyOnCi
@FlakyOnCi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SelectionGestureRoboTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private var bookId = 0L
    private val title = "划词命中测试书"

    companion object {
        init {
            // Robolectric 的 SQLite 实现不支持连接跨线程复用（"Illegal connection pointer"），
            // 须在首次访问数据库前置位：Room 改走单线程执行器
            Graph.testSingleThreadDb = true
        }

        @JvmStatic
        @AfterClass
        fun restoreDbFlag() {
            Graph.testSingleThreadDb = false
        }
    }

    /** 每行一条、互不相同的短句（6 字 + 换行）；长按选中的是「行+序号」，到句号为止 */
    private val lines = (1..200).map { String.format(Locale.ROOT, "行%04d。", it) }
    private val bookText: String = TextNormalizer.normalize(lines.joinToString("\n"))
    private val defaults = ReaderPrefs()

    /** 与 ReaderScreen / 分页引擎相同的排版参数：默认字号、行距 */
    private fun textPaint() = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = with(rule.density) { defaults.fontSp.sp.toPx() }
    }

    private fun layoutOf(pageText: String, widthPx: Int): StaticLayout = StaticLayout.Builder
        .obtain(pageText, 0, pageText.length, textPaint(), widthPx)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(0f, defaults.lineSpacing)
        .setIncludePad(false)
        .build()

    private fun paginate(widthPx: Int, heightPx: Int): List<PaginationEngine.Page> =
        PaginationEngine(textPaint(), widthPx, heightPx, defaults.lineSpacing)
            .paginate(SpannableStringBuilder(bookText))

    /** 页内第 [k] 行的「行+序号」（每行 7 个字符：6 字 + 换行） */
    private fun wordOn(pageText: String, k: Int): String = pageText.substring(k * 7, k * 7 + 5)

    @After
    fun tearDownDb() {
        Graph.resetForTest()
    }

    private fun seedBook(mode: ReadMode) {
        runBlocking {
            val chapters = ChapterParser.parse(bookText)
            assertEquals("夹具前提：整本书是一章", 1, chapters.size)
            bookId = Graph.bookRepository.createBook(
                title, "select-test.txt", bookText.toByteArray(Charsets.UTF_8).size.toLong(),
                "UTF-8", bookText.length, chapters.size
            )
            Graph.bookRepository.writeBookFile(bookId, bookText)
            Graph.bookRepository.saveChapters(bookId, chapters, bookText)
            Graph.settingsRepository.update { it.copy(readMode = mode) }
            Graph.settingsRepository.prefs // 触发 DataStore 初始化
        }
    }

    private fun openBook() {
        rule.onAllNodesWithText(title)[0].performClick()
        // 等章节加载 + 分页 + 首帧布局：IO 在真实后台线程，主线程靠空闲驱动
        repeat(20) {
            rule.runOnIdle {}
            if (rule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(500)
        }
        throw AssertionError("阅读页的滚动/翻页容器迟迟未出现")
    }

    private val copyLabel: String get() = ctx.getString(R.string.hl_copy)

    /** 点工具条「复制」，返回剪贴板内容 */
    private fun copySelection(): String {
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText(copyLabel).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(copyLabel).performClick()
        rule.waitForIdle()
        return copiedTextOrEmpty()
    }

    private fun copiedTextOrEmpty(): String {
        val cm = rule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
    }

    /** 页面列表项在根坐标中的位置与尺寸（未裁剪：卷出屏幕的部分也算，top 可为负） */
    private class PageItem(val left: Float, val top: Float, val width: Int, val height: Int) {
        val bottom: Float get() = top + height
    }

    private fun pageItem(idx: Int): PageItem {
        val n = rule.onNodeWithTag("sp-$idx").fetchSemanticsNode()
        // 不能用 boundsInRoot：它被列表视口裁剪过，页面卷出屏幕后顶边恒等于视口顶
        return PageItem(n.positionInRoot.x, n.positionInRoot.y, n.size.width, n.size.height)
    }

    @Test
    fun scrollMode_selectionFollowsTheFinger_onAPartiallyScrolledPage() {
        seedBook(ReadMode.SCROLL)
        openBook()
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("sp-0").fetchSemanticsNodes().isNotEmpty() }
        // 等进度恢复协程跑完（它会 scrollToItem 回到保存位置），否则滚动会被它拉回
        Thread.sleep(1500)
        rule.runOnIdle {}

        val padY = with(rule.density) { defaults.paddingV.dp.toPx() }
        // 用手指把第 0 页向上卷走一截——自由滚动后，页面通常只露出一部分。
        // 慢速滑动，避免惯性把整页卷过去（那样首个可见项就不再是第 0 页）
        var b = pageItem(0)
        repeat(3) {
            if (padY - b.top > 40f) return@repeat
            rule.onNode(hasScrollAction()).performTouchInput {
                swipeUp(startY = height * 0.75f, endY = height * 0.75f - 110f, durationMillis = 1500)
            }
            rule.waitForIdle()
            Thread.sleep(500)
            rule.runOnIdle {}
            b = pageItem(0)
        }
        val scrolled = padY - b.top
        assertTrue("页面应被卷走一部分，实际 ${scrolled}px", scrolled > 40f)
        // 第 0 页仍有大半露在屏上：后面按的几行都在它里面
        assertTrue("第 0 页被卷出太多：bottom=${b.bottom}", b.bottom > padY + b.height * 0.5f)

        val pages = paginate(b.width, b.height)
        val page0 = bookText.substring(pages[0].start, pages[0].end)
        val lay = layoutOf(page0, b.width)
        fun at(k: Int, dx: Float = 5f) = Offset(
            b.left + dx,
            b.top + (lay.getLineTop(k) + lay.getLineBottom(k)) / 2f
        )

        // 长按第 7 行：选中的就是手指下这一行
        rule.onRoot().performTouchInput { longClick(at(7)) }
        assertEquals(wordOn(page0, 7), copySelection())

        // 按住终点手柄的把手向右拖：经过多次移动事件选区始终跟手，并且停在这一行（扩展到句号）。
        // 把手在行的下方，若按手指位置换算，一拖就落到下一行
        rule.onRoot().performTouchInput { longClick(at(8)) }
        val endA = SelectionGeometry.handlePoint(lay, 8 * 7 + 5, isEnd = true)
        val endKnob = Offset(b.left + endA.x, b.top + endA.y + 8f)
        rule.onRoot().performTouchInput {
            down(endKnob)
            repeat(6) { i -> moveTo(endKnob + Offset(5f * (i + 1), 0f)); advanceEventTime(16) }
            up()
        }
        val extended = copySelection()
        assertTrue(
            "拖终点应停在本行并扩展到句号，实际「$extended」",
            extended == "${wordOn(page0, 8)}。" || extended == "${wordOn(page0, 8)}。\n"
        )

        // 按住起点手柄的把手向右拖 45px：选区从手指所在的字符边界开始（边界位置取自排版结果；
        // getOffsetForHorizontal 返回的是页内绝对偏移）
        val dx = 45f
        val wantStart = lay.getOffsetForHorizontal(9, dx)
        rule.onRoot().performTouchInput { longClick(at(9)) }
        val startA = SelectionGeometry.handlePoint(lay, 9 * 7, isEnd = false)
        val startKnob = Offset(b.left + startA.x, b.top + startA.y + 8f)
        rule.onRoot().performTouchInput {
            down(startKnob)
            repeat(9) { i -> moveTo(startKnob + Offset(5f * (i + 1), 0f)); advanceEventTime(16) }
            up()
        }
        assertEquals(page0.substring(wantStart, 9 * 7 + 5), copySelection())

        // 长按后不抬指、直接向下拖：选区扩展到下一行，页面不跟着滚动
        val from = at(11)
        val lineHeight = (lay.getLineBottom(11) - lay.getLineTop(11)).toFloat()
        val toX = 40f
        val wantEnd = lay.getOffsetForHorizontal(12, toX)
        rule.onRoot().performTouchInput {
            down(from)
            advanceEventTime(700) // 超过长按阈值
            repeat(4) { i ->
                moveTo(Offset(b.left + toX, from.y + lineHeight * (i + 1) / 4f))
                advanceEventTime(16)
            }
            up()
        }
        assertEquals(page0.substring(11 * 7, wantEnd), copySelection())
    }

    @Test
    fun pageMode_selectionComesFromThePageActuallyShown() {
        seedBook(ReadMode.PAGE)
        openBook()

        val root = rule.onRoot().fetchSemanticsNode()
        val padX = with(rule.density) { defaults.paddingH.dp.toPx() }
        val padY = with(rule.density) { defaults.paddingV.dp.toPx() }
        val footer = with(rule.density) { 26.dp.roundToPx() }
        val pages = paginate(root.size.width - 2 * padX.toInt(), root.size.height - 2 * padY.toInt() - footer)
        assertTrue("夹具前提：应有多页，实际 ${pages.size}", pages.size > 3)

        // 点右侧翻到下一页
        val w = root.size.width.toFloat()
        val h = root.size.height.toFloat()
        rule.onRoot().performTouchInput { click(Offset(w * 0.9f, h * 0.5f)) }
        rule.waitForIdle()
        Thread.sleep(300)
        rule.runOnIdle {}

        // 长按当前页第 2 行：选中的必须来自这一页（翻过页后，旧实现仍按旧页码换算）
        val page1 = bookText.substring(pages[1].start, pages[1].end)
        val lay = layoutOf(page1, root.size.width - 2 * padX.toInt())
        val p = Offset(padX + 5f, padY + (lay.getLineTop(2) + lay.getLineBottom(2)) / 2f)
        rule.onRoot().performTouchInput { longClick(p) }
        assertEquals(wordOn(page1, 2), copySelection())
    }
}
