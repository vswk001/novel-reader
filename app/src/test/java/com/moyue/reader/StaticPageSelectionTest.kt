package com.moyue.reader

import android.graphics.Bitmap
import android.text.StaticLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.moyue.reader.reader.PaginationEngine
import com.moyue.reader.reader.StaticPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * StaticPage 的选区绘制。
 *
 * 旧实现把选区做成文本 Span：选区每变一次（拖动手柄的每个移动事件），屏幕上每页都要重新
 * substring + 建整页 StaticLayout——这是拖动卡顿的来源。现在选区只在绘制阶段读取。
 */
// CI 慢 runner 上会因 Compose 测试框架的空闲等待时序缺陷而超时，详见 FlakyOnCi
@FlakyOnCi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StaticPageSelectionTest {

    // 用应用自带的 Activity 承载：Robolectric 解析不到 ui-test-manifest 里的 ComponentActivity
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    /** 每行一条短句；行高 36px（20px 字号 × 1.5 行距） */
    private val text = (1..40).joinToString("\n") { String.format(Locale.ROOT, "行%04d。", it) }
    private val lineH = 36

    private fun showPage(selection: androidx.compose.runtime.MutableState<IntRange?>, onLayoutBuilt: (StaticLayout) -> Unit) {
        // Activity 已有自己的内容：直接在它的 ComposeView 上替换（测试规则不允许对已有内容的 Activity 再 setContent）
        val content = rule.activity.findViewById<android.view.ViewGroup>(android.R.id.content)
        (content.getChildAt(0) as androidx.compose.ui.platform.ComposeView).setContent {
            Box(Modifier.size(300.dp, 440.dp)) {
                StaticPage(
                    text = text,
                    page = PaginationEngine.Page(0, text.length),
                    textSizePx = 20f,
                    serif = false,
                    lineSpacing = 1.5f,
                    widthPx = 300,
                    textColor = Color.Black,
                    selection = selection,
                    onLayoutBuilt = { _, l -> onLayoutBuilt(l) }
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun changingSelectionDoesNotRebuildTheLayout() {
        val registered = mutableListOf<StaticLayout>()
        val sel = mutableStateOf<IntRange?>(null)
        showPage(sel) { registered += it }
        assertEquals(1, registered.size)
        val layout = registered.single()

        repeat(30) { i ->
            sel.value = i..(i + 20)
            rule.waitForIdle()
        }
        // 选区变了 30 次：排版对象自始至终是同一个，也没有被重新登记
        assertEquals("选区变化不应重建排版", 1, registered.size)
        assertSame(layout, registered.single())
    }

    @Test
    fun selectionIsPaintedAndHandlesAppearAtItsEnds() {
        val sel = mutableStateOf<IntRange?>(null)
        showPage(sel) {}
        val before = snapshot()

        // 第 2 行（下标 1）开头 → 第 6 行（下标 5）的第 3 个字之后
        sel.value = 7..37
        rule.waitForIdle()
        val after = snapshot()

        fun lineTop(k: Int) = k * lineH
        // 选区覆盖的行：底色变了
        assertTrue("选区内应有高亮", differs(before, after, 4, lineTop(3) + 2, 116, lineTop(3) + lineH - 2) > 0)
        // 起点手柄：第 2 行行底附近
        assertTrue("起点手柄应画出", differs(before, after, 0, lineTop(1) + 2, 14, lineTop(1) + lineH + 14) > 0)
        // 终点手柄：x=60（3 个字宽）、第 6 行行底附近
        assertTrue("终点手柄应画出", differs(before, after, 50, lineTop(5) + 4, 72, lineTop(5) + lineH + 14) > 0)
        // 选区之外的行：与没有选区时逐像素相同
        assertEquals(0, differs(before, after, 0, lineTop(9), 300, lineTop(11)))
    }

    /** Robolectric 没有真实的绘制呈现（测试框架的截图接口等不到帧）：直接把窗口画进 Bitmap */
    private fun snapshot(): Bitmap {
        val view = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(android.graphics.Canvas(bmp)) }
        return bmp
    }

    private fun differs(a: Bitmap, b: Bitmap, left: Int, top: Int, right: Int, bottom: Int): Int {
        var n = 0
        for (y in top until bottom) {
            for (x in left until right) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) n++
            }
        }
        return n
    }
}
