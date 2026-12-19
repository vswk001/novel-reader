package com.moyue.reader.reader

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PointF
import android.os.BatteryManager
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Magnifier
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.moyue.reader.R
import com.moyue.reader.data.repo.ClickZone
import com.moyue.reader.data.repo.PageAnim
import com.moyue.reader.data.repo.ReadMode
import com.moyue.reader.data.repo.ReaderThemeKind
import com.moyue.reader.di.Graph
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@Composable
fun ReaderScreen(onBack: () -> Unit) {
    val vm: ReaderViewModel = viewModel()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val prefs = ui.prefs
    val isDarkSystem = isSystemInDarkTheme()
    val palette = remember(prefs.theme, prefs.themeFollowSystem, isDarkSystem) {
        if (prefs.themeFollowSystem && isDarkSystem) ReaderThemes.of(ReaderThemeKind.BLACK)
        else ReaderThemes.of(prefs.theme)
    }

    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()

    // ---------- 排版参数 ----------
    val density = LocalDensity.current
    var textAreaSize by remember { mutableStateOf(IntSize.Zero) }
    val textSizePx = with(density) { prefs.fontSp.sp.toPx() }
    val padH = prefs.paddingH.dp
    val padV = prefs.paddingV.dp
    val footerReserve = 26.dp

    val spec = remember(textAreaSize, textSizePx, prefs.lineSpacing, prefs.serif) {
        if (textAreaSize != IntSize.Zero) {
            ReaderViewModel.LayoutSpec(
                pageWidth = textAreaSize.width,
                pageHeight = textAreaSize.height,
                textSizePx = textSizePx,
                lineSpacing = prefs.lineSpacing,
                serif = prefs.serif
            )
        } else null
    }
    LaunchedEffect(spec) {
        spec?.let { vm.applySpec(it) }
    }

    val scrollState = rememberLazyListState()

    // ---------- 翻页（PAGE 模式用 Pager） ----------
    val pagerState = rememberPagerState(initialPage = 0) { ui.pages.size }

    // 长生命周期闭包（pager 同步、生命周期回调、手势处理）必须读最新状态：
    // 首帧捕获的默认偏好（readMode=PAGE 等）在 DataStore 发射前是过期值；
    // 翻页、重排后页表与页码也已变化。一律经下面的 State 现取现用
    val latestUi by androidx.compose.runtime.rememberUpdatedState(ui)
    val latestPrefs by androidx.compose.runtime.rememberUpdatedState(prefs)
    val latestDensity by androidx.compose.runtime.rememberUpdatedState(density)

    // ---------- 文本选择 / 划线高亮 ----------
    val pageLayouts = remember { androidx.compose.runtime.snapshots.SnapshotStateMap<Int, StaticLayout>() }
    // 选区（章节内绝对区间 [first, last]，null=无）。用单个 State 而不是两个 Int：
    // 页面只在绘制阶段读它，拖动手柄时每帧仅重绘选区，不重组、不重建排版
    val sel = remember { mutableStateOf<IntRange?>(null) }
    // 正在拖动的手柄：-1 无，0 起点，1 终点。拖动期间的滚动/翻页不清选区
    var draggingHandle by remember { mutableIntStateOf(-1) }
    var editHl by remember { mutableStateOf<com.moyue.reader.data.db.HighlightEntity?>(null) }
    var newNoteSel by remember { mutableStateOf<IntRange?>(null) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val imageDir = remember(ui.book?.id) {
        ui.book?.let { Graph.bookRepository.imageDir(it.id) }
    }

    // 注册表只移除自己登记的那一份：同键的新旧实例交替时，旧实例的 dispose 不得误删新布局
    fun registerLayout(k: Int, l: StaticLayout) { pageLayouts[k] = l }
    fun unregisterLayout(k: Int, l: StaticLayout) {
        if (pageLayouts[k] === l) pageLayouts.remove(k)
    }

    fun clearSelection() {
        sel.value = null
    }

    /** 设定选区的一端。[boundary] 是字符边界（章节内偏移）：起点 = 首个选中字，终点 = 末字之后 */
    fun setSelectionPoint(isStart: Boolean, boundary: Int) {
        val cur = sel.value ?: return
        val b = boundary.coerceIn(0, latestUi.chapterText.length)
        sel.value = if (isStart) min(b, cur.last)..cur.last else cur.first..max(b - 1, cur.first)
    }

    /** 此刻落在屏幕上的已排版页面：滚动模式取视口内各页，翻页模式取 Pager 停稳的当前页 */
    fun placedPages(): List<SelectionGeometry.PlacedPage> {
        val padX = with(latestDensity) { latestPrefs.paddingH.dp.toPx() }
        val padY = with(latestDensity) { latestPrefs.paddingV.dp.toPx() }
        return if (latestPrefs.readMode == ReadMode.SCROLL) {
            SelectionGeometry.visiblePages(
                latestUi.pages, pageLayouts,
                scrollState.layoutInfo.visibleItemsInfo.map {
                    SelectionGeometry.VisibleItem(it.key, it.offset, it.size)
                },
                padX, padY
            )
        } else {
            SelectionGeometry.singlePage(
                latestUi.pages, pagerState.settledPage, pageLayouts, padX, padY, textAreaSize.height
            )
        }
    }

    /** 根坐标 → 字符边界；没按在文字上（留白、章节按钮、页脚）返回 null */
    fun hitText(pos: Offset): SelectionGeometry.Hit? =
        SelectionGeometry.hit(placedPages(), pos.x, pos.y, requireText = true)

    /** 拖动手柄时的换算：手指越出文字则钳制到最近的首/末字符 */
    fun hitForDrag(pos: Offset): SelectionGeometry.Hit? =
        SelectionGeometry.hit(placedPages(), pos.x, pos.y, requireText = false)

    /** 长按 → 选中词 */
    fun selectWordAt(pos: Offset) {
        val hit = hitText(pos) ?: return
        sel.value = PageSpans.wordAt(latestUi.chapterText, hit.boundary)
    }

    /** 手指按中的手柄（及其锚点）；不在手柄上返回 null */
    fun handleAt(pos: Offset): SelectionGeometry.HandleHit? = SelectionGeometry.handleAt(
        placedPages(), sel.value, pos.x, pos.y, with(latestDensity) { HANDLE_TOUCH_RADIUS.toPx() }
    )

    /** 手柄锚点在根坐标中的位置（放大镜对准这里，而不是手指） */
    fun handleScreenPoint(hit: SelectionGeometry.Hit, isEnd: Boolean): Offset {
        val p = SelectionGeometry.handlePoint(hit.page.layout, hit.boundary - hit.page.page.start, isEnd)
        return Offset(hit.page.originX + p.x, hit.page.originY + p.y)
    }

    /** 滚动模式拖动选区时，手指停在正文区上/下边缘的自动滚动量（像素/帧）；不在边缘为 0 */
    fun edgeScrollDelta(pos: Offset): Float {
        if (latestPrefs.readMode != ReadMode.SCROLL || textAreaSize.height <= 0) return 0f
        val padY: Float
        val edge: Float
        val speed: Float
        with(latestDensity) {
            padY = latestPrefs.paddingV.dp.toPx()
            edge = EDGE_SCROLL_ZONE.toPx()
            speed = EDGE_SCROLL_SPEED.toPx()
        }
        val bottom = padY + textAreaSize.height
        return when {
            pos.y < padY + edge -> -speed * ((padY + edge - pos.y) / edge).coerceIn(0f, 1f)
            pos.y > bottom - edge -> speed * ((pos.y - (bottom - edge)) / edge).coerceIn(0f, 1f)
            else -> 0f
        }
    }

    // 放大镜：拖动手柄时放大显示手柄处的文字（API 28+；个别 ROM/测试环境创建或显示失败则不显示）
    val rootView = LocalView.current
    val magnifier = remember(rootView) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) runCatching { Magnifier(rootView) }.getOrNull()
        else null
    }
    /** 放大镜对准 [pos]；传 null 收起 */
    fun Magnifier?.showAt(pos: Offset?) {
        if (pos == null) this?.let { runCatching { it.dismiss() } }
        else this?.let { runCatching { it.show(pos.x, pos.y) } }
    }

    // 翻页/切章/菜单打开时清除选区（拖动手柄带动的滚动不算）
    LaunchedEffect(ui.pageIdx, ui.chapterIdx, ui.menuVisible) {
        if (draggingHandle < 0) clearSelection()
    }

    /** 点击命中已有高亮 */
    fun highlightAt(pos: Offset): com.moyue.reader.data.db.HighlightEntity? {
        val hit = hitText(pos) ?: return null
        return latestUi.highlights.firstOrNull {
            it.chapterIdx == latestUi.chapterIdx && hit.boundary >= it.start && hit.boundary < it.end
        }
    }

    // ---------- 亮度手势：左半屏上下拖动调节（松手持久化，拖动中实时生效） ----------
    var brightnessDragActive by remember { mutableStateOf(false) }
    var brightnessHud by remember { mutableStateOf<Float?>(null) }
    var brightnessStartY by remember { mutableStateOf(0f) }
    var brightnessStartVal by remember { mutableStateOf(0.5f) }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            // latestPrefs：首帧默认值(PAGE)未更新前不得误上报翻页模式页码
            if (latestPrefs.readMode == ReadMode.PAGE) vm.onPageSettled(page)
        }
    }
    LaunchedEffect(ui.pages, ui.pageIdx) {
        if (latestPrefs.readMode == ReadMode.PAGE && ui.pages.isNotEmpty() &&
            pagerState.settledPage != ui.pageIdx &&
            !pagerState.isScrollInProgress
        ) {
            pagerState.scrollToPage(ui.pageIdx)
        }
    }

    val turnPage: (Int) -> Unit = { dir ->
        scope.launch {
            val target = pagerState.currentPage + dir
            if (target < 0) {
                vm.prevChapter()
            } else if (target >= ui.pages.size) {
                vm.nextChapter()
            } else {
                pagerState.animateScrollToPage(target)
            }
        }
    }

    /** 音量键/点击 共用的翻页入口：PAGE 模式翻页，SCROLL 模式按页滚动 */
    fun pageAction(dir: Int) {
        if (prefs.readMode == ReadMode.SCROLL) {
            scope.launch {
                val pageH = textAreaSize.height.toFloat()
                if (pageH > 0f) {
                    scrollState.animateScrollBy(dir * pageH)
                }
            }
        } else {
            turnPage(dir)
        }
    }

    // ---------- 窗口能力：常亮 / 亮度 ----------
    DisposableEffect(prefs.keepScreenOn) {
        val window = activity?.window
        if (prefs.keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    DisposableEffect(prefs.brightnessFollowSystem, prefs.brightness) {
        val window = activity?.window
        val lp = window?.attributes
        if (lp != null) {
            lp.screenBrightness = if (prefs.brightnessFollowSystem) {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            } else {
                prefs.brightness.coerceIn(0.02f, 1f)
            }
            window.attributes = lp
        }
        onDispose {
            if (lp != null) {
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window?.attributes = lp
            }
        }
    }

    // ---------- 沉浸式：阅读期间（含菜单打开）始终保持全屏，避免系统栏弹出遮挡菜单 ----------
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            activity?.window?.let { w ->
                WindowCompat.getInsetsController(w, view)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // ---------- 阅读时长统计与退出进度 ----------
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        /** 退出时按用户"正在看"的页持久化（动画未落定的 settledPage 会落后一页） */
        fun visiblePage(): Int? {
            if (latestUi.pages.isEmpty()) {
                com.moyue.reader.data.repo.PosLog.log("VISNULL", "pages=0 mode=", latestPrefs.readMode)
                return null
            }
            return if (latestPrefs.readMode == ReadMode.SCROLL) {
                val header = if (latestUi.chapterIdx > 0) 1 else 0
                (scrollState.firstVisibleItemIndex - header).coerceIn(0, latestUi.pages.size - 1)
            } else {
                pagerState.currentPage.coerceIn(0, latestUi.pages.size - 1)
            }
        }

        /** 滚动模式：视口顶第一个可见字符（全书绝对偏移，行级精度），取不到布局时返回 null 回退整页粒度 */
        fun preciseCharOffset(): Int? {
            val st = latestUi
            if (st.pages.isEmpty() || latestPrefs.readMode != ReadMode.SCROLL) return null
            val chStart = st.chapters.getOrNull(st.chapterIdx)?.charStart ?: 0
            val header = if (st.chapterIdx > 0) 1 else 0
            // 顶部还停在「上一章」按钮内 = 处于章节最顶
            if (header == 1 && scrollState.firstVisibleItemIndex == 0) {
                return chStart + st.pages.first().start
            }
            val idx = (scrollState.firstVisibleItemIndex - header).coerceIn(0, st.pages.size - 1)
            val page = st.pages[idx]
            val px = scrollState.firstVisibleItemScrollOffset
            if (px <= 0) return chStart + page.start
            val layout = pageLayouts[page.start]
            if (layout != null) {
                // +2px 容差：定位像素恰压行边界偏 1px 时，避免取到上一行（远小于最小行高）
                val line = layout.getLineForVertical(px + 2).coerceIn(0, layout.lineCount - 1)
                return chStart + page.start + layout.getLineStart(line)
            }
            // 布局尚未注册（滚动刚停就退出的时序）：按页内比例插值，误差不超过一行，
            // 绝不退回页顶（一页可达 20-30 行）
            val span = (page.end - page.start).coerceAtLeast(1)
            val ratio = (px.toFloat() / textAreaSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
            return chStart + page.start + (span * ratio).toInt()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> vm.onReaderVisible()
                Lifecycle.Event.ON_PAUSE -> vm.onReaderHidden(visiblePage(), preciseCharOffset())
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.onReaderHidden(visiblePage(), preciseCharOffset())
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            vm.flushReadTime()
        }
    }

    // ---------- 音量键翻页 ----------
    DisposableEffect(prefs.volumeKeyTurn, prefs.readMode) {
        if (prefs.volumeKeyTurn) {
            Graph.volumeKeyHandler = { keyCode ->
                when (keyCode) {
                    KeyEvent.KEYCODE_VOLUME_UP -> {
                        pageAction(-1)
                        true
                    }
                    KeyEvent.KEYCODE_VOLUME_DOWN -> {
                        pageAction(1)
                        true
                    }
                    else -> false
                }
            }
        } else {
            Graph.volumeKeyHandler = null
        }
        onDispose {
            Graph.volumeKeyHandler = null
        }
    }

    // ---------- 主体 ----------
    // 点击检测挂在根节点：拖动被上层滚动/翻页消费即视为非点击，
    // 纯点击才触发菜单/翻页——滚动模式的手指滑动因此不被拦截
    Box(
        Modifier
            .fillMaxSize()
            .background(palette.bg)
            // 自动滚动时：正文区任意触摸立即停止（菜单打开时除外——先收菜单）
            .pointerInput(ui.autoScroll, ui.menuVisible) {
                if (ui.autoScroll && !ui.menuVisible) {
                    awaitEachGesture {
                        awaitFirstDown(pass = PointerEventPass.Initial, requireUnconsumed = false)
                        vm.setAutoScroll(false)
                    }
                }
            }
            // 亮度手势（菜单关闭时左半屏竖向拖动；翻页模式下生效）
            .pointerInput(prefs.brightnessFollowSystem, ui.menuVisible, prefs.readMode) {
                detectVerticalDragGestures(
                    onDragStart = { pos ->
                        // 滚动模式收窄到左 30%，减少与滚动手势的冲突
                        val zone = if (prefs.readMode == ReadMode.SCROLL) 0.3f else 0.5f
                        if (!ui.menuVisible && pos.x < size.width * zone) {
                            brightnessDragActive = true
                            brightnessStartY = pos.y
                            brightnessStartVal =
                                if (prefs.brightnessFollowSystem) 0.5f else prefs.brightness
                            brightnessHud = brightnessStartVal
                        }
                    },
                    onVerticalDrag = { change, _ ->
                        if (brightnessDragActive) {
                            val v = (brightnessStartVal +
                                (change.position.y - brightnessStartY) / (size.height * 0.7f))
                                .coerceIn(0.02f, 1f)
                            brightnessHud = v
                            activity?.window?.let { w ->
                                w.attributes = w.attributes.also { it.screenBrightness = v }
                            }
                        }
                    },
                    onDragEnd = {
                        if (brightnessDragActive) {
                            brightnessDragActive = false
                            brightnessHud?.let { v ->
                                vm.updatePrefs {
                                    it.copy(brightness = v, brightnessFollowSystem = false)
                                }
                            }
                            brightnessHud = null
                        }
                    },
                    onDragCancel = {
                        brightnessDragActive = false
                        brightnessHud = null
                    }
                )
            }
            // 选区手柄拖动 / 长按后不抬指继续拖动扩展选区。
            // 在 Initial 阶段处理并消费事件：先于滚动/翻页容器拿到事件，它们不会把手势当成滑动；
            // 点击检测也会因事件被消费而取消，松手时不会误清选区。
            // 不设 key：闭包里的状态全部现取（latestXxx / sel），拖动过程中处理器不会被重建打断
            .pointerInput(Unit) {
                // 手势块内不能直接 launch；边缘自动滚动需要与事件循环并行的逐帧协程，故外包一层作用域
                kotlinx.coroutines.coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown(pass = PointerEventPass.Initial, requireUnconsumed = false)
                    val grabbed = handleAt(down.position)
                    var which = grabbed?.which ?: -1
                    // 按下时没有选区：之后选区出现 = 长按选中，不抬指继续拖即扩展选区
                    val extend = grabbed == null && sel.value == null
                    if (grabbed == null && !extend) return@awaitEachGesture
                    // 按住手柄时手指相对锚点的偏移：之后按「锚点跟着手指走」换算，而不是按手指位置。
                    // 把手在行的下方，直接按手指位置换算会落到下一行
                    val grabOffset = if (grabbed != null) {
                        down.position - Offset(grabbed.x, grabbed.y)
                    } else Offset.Zero
                    if (grabbed != null) {
                        down.consume()
                        draggingHandle = which
                    }
                    var edgeJob: kotlinx.coroutines.Job? = null
                    try {
                        var pointer = down.position
                        // 滚动模式：手指停在正文区上下边缘时自动滚动，选区跨页延伸
                        edgeJob = launch {
                            while (isActive) {
                                withFrameNanos { }
                                val dy = if (which >= 0) edgeScrollDelta(pointer) else 0f
                                if (dy != 0f) {
                                    scrollState.scrollBy(dy)
                                    hitForDrag(pointer - grabOffset)?.let {
                                        setSelectionPoint(which == 0, it.boundary)
                                    }
                                }
                            }
                        }
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull() ?: break
                            if (change.changedToUpIgnoreConsumed()) break
                            pointer = change.position
                            val hit = hitForDrag(pointer - grabOffset) ?: continue
                                if (which < 0) {
                                    // 长按扩展：手指移动超过触摸溢出阈值后，按相对选区的位置/方向决定拖哪一端
                                    val range = sel.value ?: continue
                                    if ((pointer - down.position).getDistance() < viewConfiguration.touchSlop) {
                                        continue
                                    }
                                    which = when {
                                        hit.boundary <= range.first -> 0
                                        hit.boundary > range.last -> 1
                                        pointer.x < down.position.x -> 0
                                        else -> 1
                                    }
                                }
                                draggingHandle = which
                                setSelectionPoint(which == 0, hit.boundary)
                                change.consume()
                                magnifier.showAt(handleScreenPoint(hit, isEnd = which == 1))
                            }
                        } finally {
                            edgeJob?.cancel()
                            magnifier.showAt(null)
                            draggingHandle = -1
                        }
                    }
                }
            }
            .pointerInput(prefs.tapZone, prefs.readMode, ui.menuVisible, ui.autoScroll, ui.chapterIdx) {
                detectTapGestures(
                    onLongPress = { pos ->
                        if (!ui.menuVisible && !ui.autoScroll) selectWordAt(pos)
                    },
                    onTap = { offset ->
                        // 优先级：收菜单 > 停滚动 > 命中高亮 > 清选区 > 区域翻页/呼出菜单
                        if (ui.menuVisible) {
                            vm.setMenuVisible(false)
                            return@detectTapGestures
                        }
                        if (ui.autoScroll) {
                            vm.setAutoScroll(false)
                            return@detectTapGestures
                        }
                        highlightAt(offset)?.let {
                            editHl = it
                            return@detectTapGestures
                        }
                        // 已有选区时，点在别处 = 收起选区（按在手柄上的由上方拖动处理接管，到不了这里）
                        if (sel.value != null) {
                            clearSelection()
                            return@detectTapGestures
                        }
                        if (prefs.readMode == ReadMode.SCROLL || prefs.tapZone == ClickZone.OFF) {
                            vm.toggleMenu()
                            return@detectTapGestures
                        }
                    val w = size.width
                    val h = size.height
                    when (prefs.tapZone) {
                        ClickZone.TOP_BOTTOM -> when {
                            offset.y < h * 0.3f -> pageAction(-1)
                            offset.y > h * 0.7f -> pageAction(1)
                            else -> vm.toggleMenu()
                        }
                        else -> when {
                            offset.x < w * 0.28f -> pageAction(-1)
                            offset.x > w * 0.72f -> pageAction(1)
                            else -> vm.toggleMenu()
                        }
                    }
                })
            }
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = padH, vertical = padV)
                .padding(bottom = footerReserve)
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .onSizeChanged { textAreaSize = it }
            ) {
                when {
                    ui.pages.isEmpty() && ui.book == null -> Text(
                        stringResource(R.string.txt_book_missing),
                        color = palette.secondary,
                        modifier = Modifier.align(Alignment.Center)
                    )

                    // 含正常加载与偶现竞态兜底：pages 空 + 书存在 → 加载态并自动重排自愈
                    ui.pages.isEmpty() -> Box(Modifier.fillMaxSize()) {
                        CircularProgressIndicator(
                            modifier = Modifier.align(Alignment.Center),
                            color = palette.secondary
                        )
                        LaunchedEffect(ui.chapterText, ui.chapterIdx, ui.loading) {
                            delay(800)
                            if (ui.pages.isEmpty()) vm.repaginate()
                        }
                    }

                    // 页表与文本不匹配（首页起点即越界）→ 视为分页竞态残留，重排自愈
                    ui.pages.first().start >= ui.chapterText.length && ui.pages.last().end > ui.chapterText.length -> Box(
                        Modifier.fillMaxSize()
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.align(Alignment.Center),
                            color = palette.secondary
                        )
                        LaunchedEffect(ui.chapterText, ui.pages) {
                            delay(300)
                            vm.repaginate()
                        }
                    }

                    prefs.readMode == ReadMode.SCROLL -> ScrollReaderContent(
                        ui = ui,
                        vm = vm,
                        scrollState = scrollState,
                        pageHeightPx = textAreaSize.height,
                        autoSpeedPx = with(density) { prefs.autoScrollSpeed.dp.toPx() },
                        textSizePx = textSizePx,
                        serif = prefs.serif,
                        lineSpacing = prefs.lineSpacing,
                        widthPx = textAreaSize.width,
                        textColor = palette.text,
                        accentColor = palette.secondary,
                        hasPrev = ui.chapterIdx > 0,
                        hasNext = ui.chapterIdx < ui.chapters.size - 1,
                        highlights = ui.highlights,
                        images = ui.images,
                        imageDir = imageDir,
                        selection = sel,
                        onLayoutBuilt = { k, l -> registerLayout(k, l) },
                        onLayoutRemoved = { k, l -> unregisterLayout(k, l) },
                        pageLayouts = pageLayouts
                    )

                    else -> HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        beyondViewportPageCount = 1
                    ) { pageIdx ->
                        val page = ui.pages.getOrNull(pageIdx)
                        if (page == null) {
                            Box(Modifier.fillMaxSize())
                        } else {
                            PageCanvas(
                                text = ui.chapterText,
                                page = page,
                                textSizePx = textSizePx,
                                serif = prefs.serif,
                                lineSpacing = prefs.lineSpacing,
                                widthPx = textAreaSize.width,
                                textColor = palette.text,
                                pageHeightPx = textAreaSize.height,
                                highlights = ui.highlights,
                                images = ui.images,
                                imageDir = imageDir,
                                selection = sel,
                                onLayoutBuilt = { k, l -> registerLayout(k, l) },
                                onLayoutRemoved = { k, l -> unregisterLayout(k, l) },
                                pageAnim = prefs.pageAnim,
                                pagerState = pagerState,
                                pageIdx = pageIdx
                            )
                        }
                    }
                }
            }
        }

        // 页脚：章节 · 页码 · 时间 · 电量
        ReaderFooter(
            palette = palette,
            bookTitle = ui.book?.title.orEmpty(),
            chapterTitle = ui.chapters.getOrNull(ui.chapterIdx)?.title.orEmpty(),
            pageIdx = ui.pageIdx,
            pageCount = ui.pages.size,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = padH + 4.dp, vertical = 4.dp)
        )

        // 亮度手势 HUD（下滑增亮；含「跟随系统」快捷按钮）
        brightnessHud?.let { v ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.menuBg.copy(alpha = 0.95f),
                shadowElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 20.dp)
            ) {
                Column(
                    Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("☀", fontSize = 13.sp, color = palette.menuText)
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier
                            .width(4.dp)
                            .height(110.dp)
                            .background(palette.divider, RoundedCornerShape(2.dp))
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(v)
                                .background(palette.menuText, RoundedCornerShape(2.dp))
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("${(v * 100).toInt()}%", fontSize = 10.sp, color = palette.menuText)
                    if (!prefs.brightnessFollowSystem) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.brightness_follow_quick),
                            fontSize = 10.sp,
                            color = palette.secondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    vm.updatePrefs { it.copy(brightnessFollowSystem = true) }
                                    activity?.window?.let { w ->
                                        w.attributes = w.attributes.also {
                                            it.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                                        }
                                    }
                                    brightnessHud = null
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // 操作反馈浮层（加书签等）
        ui.transient?.let { msg ->
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = palette.menuBg.copy(alpha = 0.95f),
                shadowElevation = 4.dp,
                modifier = Modifier.align(Alignment.Center)
            ) {
                Text(
                    msg,
                    color = palette.menuText,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
        }

        // 菜单
        ReaderMenuOverlay(
            visible = ui.menuVisible,
            ui = ui,
            palette = palette,
            vm = vm,
            onBack = onBack
        )

        // 划线工具条（选区激活时）。只随「有无选区」重组，拖动手柄期间不重组；
        // 各按钮在点击时现读选区
        val selectionActive by remember { derivedStateOf { sel.value != null } }
        if (selectionActive) {
            val len = latestUi.chapterText.length
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = palette.menuBg.copy(alpha = 0.98f),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = padV + 4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        stringResource(R.string.hl_copy),
                        color = palette.menuText,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .clickable {
                                sel.value?.let { range ->
                                    val s = range.first.coerceIn(0, len)
                                    val e = (range.last + 1).coerceIn(0, len)
                                    if (e > s) clipboard.setText(
                                        androidx.compose.ui.text.AnnotatedString(
                                            latestUi.chapterText.substring(s, e)
                                        )
                                    )
                                }
                                clearSelection()
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                    PageSpans.HIGHLIGHT_COLORS.forEachIndexed { i, c ->
                        Box(
                            Modifier
                                .padding(horizontal = 4.dp)
                                .size(20.dp)
                                .background(
                                    androidx.compose.ui.graphics.Color(c),
                                    androidx.compose.foundation.shape.CircleShape
                                )
                                .clickable {
                                    sel.value?.let { vm.addHighlight(it.first, it.last + 1, i) }
                                    clearSelection()
                                }
                        )
                    }
                    Text(
                        stringResource(R.string.hl_note),
                        color = palette.menuText,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .clickable {
                                newNoteSel = sel.value
                                clearSelection()
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.btn_close),
                        tint = palette.secondary,
                        modifier = Modifier
                            .clickable { clearSelection() }
                            .padding(8.dp)
                            .size(18.dp)
                    )
                }
            }
        }

        // 高亮编辑（点击已有划线）
        editHl?.let { h ->
            HighlightNoteDialog(
                excerpt = h.text,
                initialNote = h.note,
                initialColor = h.color,
                onSave = { n, c -> vm.updateHighlight(h, n, c); editHl = null },
                onDelete = { vm.deleteHighlight(h); editHl = null },
                onDismiss = { editHl = null }
            )
        }
        // 新建划线笔记（工具条「笔记」）
        newNoteSel?.let { sel ->
            val len = ui.chapterText.length
            HighlightNoteDialog(
                excerpt = ui.chapterText.substring(
                    sel.first.coerceIn(0, len),
                    (sel.last + 1).coerceIn(0, len)
                ),
                initialNote = "",
                initialColor = 0,
                onSave = { n, c ->
                    vm.addHighlight(sel.first, sel.last + 1, c, n)
                    newNoteSel = null
                },
                onDismiss = { newNoteSel = null }
            )
        }

        // 自动滚动专用悬浮控制条（最高层，滚动期间常驻：停止 / 减速 / 加速）
        if (ui.autoScroll) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = palette.menuBg.copy(alpha = 0.96f),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 44.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Icon(
                        Icons.Filled.PauseCircle,
                        contentDescription = stringResource(R.string.cd_stop_autoscroll),
                        tint = palette.menuText,
                        modifier = Modifier
                            .clickable { vm.setAutoScroll(false) }
                            .padding(10.dp)
                            .size(24.dp)
                    )
                    Icon(
                        Icons.Filled.Remove,
                        contentDescription = stringResource(R.string.cd_slower),
                        tint = palette.secondary,
                        modifier = Modifier
                            .clickable {
                                vm.updatePrefs {
                                    it.copy(autoScrollSpeed = (it.autoScrollSpeed - 40).coerceAtLeast(40))
                                }
                            }
                            .padding(10.dp)
                            .size(20.dp)
                    )
                    Text(
                        "${prefs.autoScrollSpeed}",
                        color = palette.menuText,
                        fontSize = 13.sp
                    )
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.cd_faster),
                        tint = palette.secondary,
                        modifier = Modifier
                            .clickable {
                                vm.updatePrefs {
                                    it.copy(autoScrollSpeed = (it.autoScrollSpeed + 40).coerceAtMost(400))
                                }
                            }
                            .padding(10.dp)
                            .size(20.dp)
                    )
                }
            }
        }
    }
}

/** 上下滚动阅读模式：LazyColumn 懒构建页面布局（大章节不再全量排版），章节首尾提供上/下一章入口 */
@Composable
private fun ScrollReaderContent(
    ui: ReaderViewModel.UiState,
    vm: ReaderViewModel,
    scrollState: LazyListState,
    pageHeightPx: Int,
    autoSpeedPx: Float,
    textSizePx: Float,
    serif: Boolean,
    lineSpacing: Float,
    widthPx: Int,
    textColor: Color,
    accentColor: Color,
    hasPrev: Boolean,
    hasNext: Boolean,
    highlights: List<com.moyue.reader.data.db.HighlightEntity> = emptyList(),
    images: List<com.moyue.reader.data.db.BookImageEntity> = emptyList(),
    imageDir: java.io.File? = null,
    selection: State<IntRange?> = remember { mutableStateOf<IntRange?>(null) },
    onLayoutBuilt: ((Int, StaticLayout) -> Unit)? = null,
    onLayoutRemoved: ((Int, StaticLayout) -> Unit)? = null,
    pageLayouts: Map<Int, StaticLayout> = emptyMap()
) {
    val headerCount = if (hasPrev) 1 else 0

    // 自动滚动：按帧推进，触底自动进入下一章；任意触摸停止（见 ReaderScreen 根手势）
    LaunchedEffect(ui.autoScroll, ui.pages, pageHeightPx) {
        if (!ui.autoScroll || pageHeightPx <= 0) return@LaunchedEffect
        var lastNs = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (lastNs != 0L) {
                val dt = (now - lastNs) / 1_000_000_000f
                scrollState.scrollBy(autoSpeedPx * dt)
                if (!scrollState.canScrollForward) {
                    if (hasNext) vm.nextChapter() else vm.setAutoScroll(false)
                    break
                }
            }
            lastNs = now
        }
    }

    // TTS 朗读翻页跟随：朗读推进 pageIdx 时滚动视口到朗读页。
    // 不 key 恢复协程（不影响进度恢复）；用户手动滚动时 isScrollInProgress 抑制跟随
    LaunchedEffect(ui.ttsRunning, ui.pageIdx, headerCount) {
        if (ui.ttsRunning && ui.pages.isNotEmpty() && !scrollState.isScrollInProgress) {
            val target = headerCount + ui.pageIdx
            if (scrollState.firstVisibleItemIndex != target) {
                scrollState.scrollToItem(target)
            }
        }
    }

    // 进度恢复先行：恢复完成前跟踪不上报——
    // 本组件仅在页表就绪后组合，跟踪流的初始值(0)会覆盖恢复页码，
    // 该覆盖又会重启恢复协程并取消进行中的 scrollToItem → 重开落回章节顶部
    var restored by remember { mutableStateOf(false) }

    // 进度跟踪：当前页 = 视口顶部可见的页（headerCount 变化需重启，否则映射偏移）
    LaunchedEffect(scrollState, ui.pages.size, headerCount) {
        snapshotFlow { scrollState.firstVisibleItemIndex }.collect { first ->
            if (restored && ui.pages.isNotEmpty()) {
                vm.onPageSettled((first - headerCount).coerceIn(0, ui.pages.size - 1))
            }
        }
    }
    // 进度恢复：分页完成或跳转后滚动到目标页（不 key pageIdx：跟踪写页码不得重启本协程）
    LaunchedEffect(ui.pages, pageHeightPx, headerCount) {
        com.moyue.reader.data.repo.PosLog.log("RST0", "pages=", ui.pages.size, "ph=", pageHeightPx, "idx=", scrollState.firstVisibleItemIndex, "prog=", scrollState.isScrollInProgress)
        if (ui.pages.isEmpty() || pageHeightPx <= 0) return@LaunchedEffect
        val target = headerCount + ui.pageIdx
        // 等首帧布局完成后再滚：未测量的 LazyList 上 scrollToItem 可能被初始布局吞掉
        withFrameNanos { }
        var attempt = 0
        while (attempt < 3) {
            if (scrollState.isScrollInProgress) break // 用户已接管手势
            if (scrollState.firstVisibleItemIndex == target) break
            scrollState.scrollToItem(target)
            withFrameNanos { } // 滚后再验证（部分机型需两帧才生效）
            attempt++
        }
        // 行级精确定位：恢复到保存字符所在行（视口顶与退出时完全一致）。
        // 目标页布局在滚动后的一帧内才组合注册：等待重试，超时才退回页顶兜底
        val absRestore = ui.restoreOffset
        if (absRestore != null && !scrollState.isScrollInProgress) {
            val pageIdx = ui.pageIdx.coerceIn(0, ui.pages.size - 1)
            ui.pages.getOrNull(pageIdx)?.let { pg ->
                var layout: StaticLayout? = null
                var tries = 0
                while (tries < 10 && !scrollState.isScrollInProgress) {
                    layout = pageLayouts[pg.start]
                    if (layout != null) break
                    withFrameNanos { }
                    tries++
                }
                if (layout != null) {
                    // absRestore 为全书绝对偏移：先减章起点再减页起点得页内字符
                    val chStart = ui.chapters.getOrNull(ui.chapterIdx)?.charStart ?: 0
                    val rel = (absRestore - chStart - pg.start)
                        .coerceIn(0, (pg.end - pg.start).coerceAtLeast(0))
                    var line = layout.getLineForOffset(rel).coerceIn(0, layout.lineCount - 1)
                    // rel 恰为某行行首（换行符歧义）时 getLineForOffset 可能返回上一行：校正到真正起始行
                    while (line > 0 && layout.getLineStart(line) > rel) line--
                    scrollState.scrollToItem(headerCount + pageIdx, layout.getLineTop(line))
                    com.moyue.reader.data.repo.PosLog.log("RESTORE", "abs=", absRestore, "line=", line)
                } else {
                    // 极端时序（布局长时间未注册）：按比例插值定位页内像素，不落页顶
                    val chStart2 = ui.chapters.getOrNull(ui.chapterIdx)?.charStart ?: 0
                    val span = (pg.end - pg.start).coerceAtLeast(1)
                    val rel2 = (absRestore - chStart2 - pg.start).coerceIn(0, span)
                    val pxFrac = (rel2.toFloat() / span * pageHeightPx).toInt()
                    scrollState.scrollToItem(headerCount + pageIdx, pxFrac)
                    com.moyue.reader.data.repo.PosLog.log("RESTORE-FB", "abs=", absRestore, "px=", pxFrac)
                }
            }
            vm.clearRestoreOffset()
        }
        restored = true
    }

    val density = LocalDensity.current
    val pageHeightDp = with(density) { pageHeightPx.toDp() }

    LazyColumn(
        state = scrollState,
        modifier = Modifier.fillMaxSize()
    ) {
        if (hasPrev) {
            item(key = "prev", contentType = "chapterBtn") {
                ScrollChapterButton(stringResource(R.string.btn_prev_chapter), accentColor) { vm.prevChapter() }
            }
        }
        items(ui.pages.size, key = { it }, contentType = { "page" }) { idx ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(pageHeightDp)
                    .testTag("sp-$idx")
            ) {
                StaticPage(
                    text = ui.chapterText,
                    page = ui.pages[idx],
                    textSizePx = textSizePx,
                    serif = serif,
                    lineSpacing = lineSpacing,
                    widthPx = widthPx,
                    textColor = textColor,
                    pageHeightPx = pageHeightPx,
                    highlights = highlights,
                    images = images,
                    imageDir = imageDir,
                    selection = selection,
                    onLayoutBuilt = onLayoutBuilt,
                    onLayoutRemoved = onLayoutRemoved,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        item(key = "tail", contentType = "chapterBtn") {
            if (hasNext) {
                ScrollChapterButton(stringResource(R.string.btn_next_chapter), accentColor) { vm.nextChapter() }
            } else {
                Text(
                    stringResource(R.string.txt_the_end),
                    color = accentColor,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun ScrollChapterButton(label: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 48.dp, vertical = 20.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(color.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = color, fontSize = 13.sp)
    }
}

/**
 * 与分页完全相同的 StaticLayout 参数渲染一页（无翻页动画，两种模式共用）；支持高亮/图片/选区。
 *
 * [selection] 以 State 传入，只在绘制阶段读取：拖动手柄时每帧只重绘选区与手柄，
 * 页面不重组、StaticLayout 不重建。旧实现把选区做成文本 Span，选区每变一次
 * 屏幕上每页都要重新 substring + 排版，是拖动卡顿的来源。
 */
@Composable
fun StaticPage(
    text: String,
    page: PaginationEngine.Page,
    textSizePx: Float,
    serif: Boolean,
    lineSpacing: Float,
    widthPx: Int,
    textColor: Color,
    pageHeightPx: Int = 0,
    highlights: List<com.moyue.reader.data.db.HighlightEntity> = emptyList(),
    images: List<com.moyue.reader.data.db.BookImageEntity> = emptyList(),
    imageDir: java.io.File? = null,
    selection: State<IntRange?> = remember { mutableStateOf<IntRange?>(null) },
    onLayoutBuilt: ((Int, StaticLayout) -> Unit)? = null,
    onLayoutRemoved: ((Int, StaticLayout) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val paint = remember(textSizePx, serif, textColor) {
        TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            typeface = if (serif) android.graphics.Typeface.SERIF else android.graphics.Typeface.DEFAULT
            color = android.graphics.Color.argb(
                (textColor.alpha * 255).toInt(),
                (textColor.red * 255).toInt(),
                (textColor.green * 255).toInt(),
                (textColor.blue * 255).toInt()
            )
        }
    }
    val from = page.start.coerceIn(0, text.length)
    val to = page.end.coerceIn(from, text.length)
    val spanned = remember(text, page, paint, widthPx, lineSpacing, highlights, images, pageHeightPx) {
        PageSpans.apply(
            text.substring(from, to), from,
            highlights, images
        ) { img ->
            if (imageDir == null || pageHeightPx <= 0) null
            else PageImageDrawable(
                java.io.File(imageDir, img.fileName),
                img.srcW, img.srcH,
                maxW = widthPx, maxH = (pageHeightPx * 0.7f).toInt()
            )
        }
    }
    val layout = remember(spanned, paint, widthPx, lineSpacing) {
        StaticLayout.Builder.obtain(spanned, 0, spanned.length, paint, widthPx.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, lineSpacing)
            .setIncludePad(false)
            .build()
    }
    // 向上注册本页布局（长按命中测试/进度恢复用）
    // key 含 layout：字号/行距重排后相同 page.start 会重建布局，必须重新注册，
    // 否则注册表里留着旧字体度量 → 行级换算错位（间歇性偏移数行的来源之一）
    if (onLayoutBuilt != null) {
        androidx.compose.runtime.DisposableEffect(page.start, layout) {
            onLayoutBuilt(page.start, layout)
            onDispose { onLayoutRemoved?.invoke(page.start, layout) }
        }
    }

    val handleColor = MaterialTheme.colorScheme.primary
    val selPath = remember(layout) { android.graphics.Path() }
    val selPaint = remember { android.graphics.Paint().apply { color = PageSpans.SELECTION_COLOR } }
    // 只在本页与选区有交集时才随选区变化重绘，其余可见页不订阅选区
    val selOnPage = remember(selection, from, to) {
        derivedStateOf { SelectionGeometry.selectionOnPage(from, to, selection.value) }
    }

    Box(modifier) {
        /**
         * 水滴形手柄：细竖线压在字符边界上，下接圆形把手。
         * [anchor] 为字符边界的行底位置（layout 局部坐标）。
         * 把手完整留在页面内：锚点贴着左右或下边缘时（行首、页面的最后一行）把手向内、向上收，
         * 否则会伸出页面被裁掉；竖线仍在字符边界上。
         */
        fun DrawScope.drawHandle(anchor: PointF) {
            val stem = 1.25.dp.toPx()
            val knobR = 9.dp.toPx()
            val knobX = anchor.x.coerceIn(knobR, (size.width - knobR).coerceAtLeast(knobR))
            val knobY = (anchor.y + 5.dp.toPx()).coerceAtMost((size.height - knobR).coerceAtLeast(0f))
            val stemTop = min(anchor.y, knobY) - 18.dp.toPx()
            val stemBottom = max(anchor.y, knobY)
            drawRoundRect(
                handleColor,
                topLeft = Offset(anchor.x - stem, stemTop),
                size = Size(stem * 2, stemBottom - stemTop),
                cornerRadius = CornerRadius(stem)
            )
            drawCircle(handleColor, radius = knobR, center = Offset(knobX, knobY))
        }

        Canvas(Modifier.fillMaxSize()) {
            val canvas = drawContext.canvas.nativeCanvas
            val sel = selOnPage.value
            // 选区画在文字下层（与系统文本选区一致）
            if (sel != null) {
                val s = (sel.first - from).coerceAtLeast(0)
                val e = (sel.last + 1 - from).coerceAtMost(layout.text.length)
                if (e > s) {
                    layout.getSelectionPath(s, e, selPath)
                    canvas.drawPath(selPath, selPaint)
                }
            }
            layout.draw(canvas)
            // 手柄只画在选区端点所在的页上
            if (sel != null) {
                if (sel.first in from until to) {
                    drawHandle(SelectionGeometry.handlePoint(layout, sel.first - from, isEnd = false))
                }
                if (sel.last in from until to) {
                    drawHandle(SelectionGeometry.handlePoint(layout, sel.last + 1 - from, isEnd = true))
                }
            }
        }
    }
}

/** 手柄的可触半径：略大于把手圆形，保证指尖容易按中 */
private val HANDLE_TOUCH_RADIUS = 24.dp

/** 拖动选区时触发自动滚动的边缘带高度，及贴边时的最大滚动速度（每帧） */
private val EDGE_SCROLL_ZONE = 56.dp
private val EDGE_SCROLL_SPEED = 7.dp

/** 翻页模式页面 + 翻页动画 */
@Composable
private fun PageCanvas(
    text: String,
    page: PaginationEngine.Page,
    textSizePx: Float,
    serif: Boolean,
    lineSpacing: Float,
    widthPx: Int,
    textColor: Color,
    pageHeightPx: Int = 0,
    highlights: List<com.moyue.reader.data.db.HighlightEntity> = emptyList(),
    images: List<com.moyue.reader.data.db.BookImageEntity> = emptyList(),
    imageDir: java.io.File? = null,
    selection: State<IntRange?> = remember { mutableStateOf<IntRange?>(null) },
    onLayoutBuilt: ((Int, StaticLayout) -> Unit)? = null,
    onLayoutRemoved: ((Int, StaticLayout) -> Unit)? = null,
    pageAnim: PageAnim,
    pagerState: PagerState,
    pageIdx: Int
) {
    val animModifier = when (pageAnim) {
        PageAnim.SLIDE -> Modifier
        PageAnim.COVER -> Modifier.graphicsLayer {
            val f = pagerState.currentPageOffsetFraction
            val isCurrent = pagerState.currentPage == pageIdx
            // 前进：当前页钉住，下一页自然滑入覆盖；后退：当前页自然滑出露出上一页
            translationX = if (f >= 0f && isCurrent) f * size.width else 0f
        }
        PageAnim.FADE -> Modifier.graphicsLayer {
            val pageOffset =
                (pagerState.currentPage - pageIdx) + pagerState.currentPageOffsetFraction
            alpha = 1f - kotlin.math.abs(pageOffset).coerceIn(0f, 1f)
        }
        PageAnim.NONE -> Modifier.graphicsLayer {
            translationX = pagerState.currentPageOffsetFraction * size.width
        }
        PageAnim.CURL -> Modifier.graphicsLayer {
            // 仿真翻页（书本式）：当前页绕书脊 3D 翻转，下一页/上一页垫底静止
            val f = pagerState.currentPageOffsetFraction
            val w = size.width
            when {
                pagerState.currentPage == pageIdx && f > 0f -> {
                    cameraDistance = 10f * density
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                    rotationY = -180f * f
                    alpha = if (f > 0.5f) (1f - (f - 0.5f) * 2f).coerceIn(0f, 1f) else 1f
                }
                pagerState.currentPage + 1 == pageIdx && f > 0f -> {
                    translationX = -(1f - f) * w
                }
                pagerState.currentPage == pageIdx && f < 0f -> {
                    // 后退时当前页保持静止，等待上一页翻回
                }
                pagerState.currentPage - 1 == pageIdx && f < 0f -> {
                    val g = -f
                    cameraDistance = 10f * density
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0.5f)
                    rotationY = 180f * g
                    translationX = (1f - g) * w
                    alpha = if (g < 0.5f) g * 2f else 1f
                }
            }
        }
    }
    StaticPage(
        text = text,
        page = page,
        textSizePx = textSizePx,
        serif = serif,
        lineSpacing = lineSpacing,
        widthPx = widthPx,
        textColor = textColor,
        pageHeightPx = pageHeightPx,
        highlights = highlights,
        images = images,
        imageDir = imageDir,
        selection = selection,
        onLayoutBuilt = onLayoutBuilt,
        onLayoutRemoved = onLayoutRemoved,
        modifier = Modifier
            .fillMaxSize()
            .then(animModifier)
    )
}

@Composable
private fun ReaderFooter(
    palette: ReaderPalette,
    bookTitle: String,
    chapterTitle: String,
    pageIdx: Int,
    pageCount: Int,
    modifier: Modifier = Modifier
) {
    var battery by remember { mutableIntStateOf(-1) }
    var clock by remember { mutableStateOf("") }

    val context = LocalContext.current
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                if (level >= 0 && scale > 0) {
                    battery = level * 100 / scale
                }
            }
        }
        // 个别 ROM/测试环境对 NOT_EXPORTED 注册抛权限异常：电池显示可降级，不影响阅读
        runCatching {
            ContextCompat.registerReceiver(
                context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    LaunchedEffect(Unit) {
        while (true) {
            clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            delay(30_000)
        }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = chapterTitle.ifBlank { bookTitle },
            color = palette.secondary,
            fontSize = 11.sp,
            maxLines = 1,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = if (pageCount > 0) "${pageIdx + 1}/$pageCount" else "",
            color = palette.secondary,
            fontSize = 11.sp
        )
        Spacer(Modifier.width(10.dp))
        Text(clock, color = palette.secondary, fontSize = 11.sp)
        Spacer(Modifier.width(10.dp))
        if (battery >= 0) {
            Box(
                Modifier
                    .width(18.dp)
                    .height(10.dp)
                    .background(palette.secondary.copy(alpha = 0.2f), RoundedCornerShape(5.dp))
                    .padding(1.dp)
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(battery / 100f)
                        .height(8.dp)
                        .background(palette.secondary, RoundedCornerShape(4.dp))
                )
            }
            Spacer(Modifier.width(2.dp))
            Text("$battery%", color = palette.secondary, fontSize = 11.sp)
        }
    }
}

private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
