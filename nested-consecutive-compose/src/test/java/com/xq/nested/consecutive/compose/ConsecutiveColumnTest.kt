package com.xq.nested.consecutive.compose

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * 所有尺寸都用 density = 1，dp 就是 px。可视区 1080 x 1000。
 * 列表 item 固定 100px 高，所以列表的真实偏移 = 第一个可见项 * 100 + 它的偏移
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1080dp-h2000dp-mdpi")
class ConsecutiveColumnTest {

    @get:Rule
    val rule = createComposeRule()

    private val vw = 1080
    private val vh = 1000

    private fun listOffset(s: LazyListState) = s.firstVisibleItemIndex * 100 + s.firstVisibleItemScrollOffset

    private fun setContent(content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(1f)) {
            Box(Modifier.requiredSize(vw.dp, vh.dp)) { content() }
        }
    }

    @Composable
    private fun Block(height: Int, tag: String = "", onClick: (() -> Unit)? = null) = Box(
        Modifier
            .fillMaxWidth()
            .height(height.dp)
            .background(Color.LightGray)
            .then(if (tag.isNotEmpty()) Modifier.testTag(tag) else Modifier)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    )

    @Composable
    private fun ConsecutiveScope.List(state: LazyListState, count: Int, tag: String = "", onItemClick: ((Int) -> Unit)? = null) =
        LazyColumn(
            state = state,
            overscrollEffect = null,
            modifier = Modifier
                .consecutiveScrollable(state)
                .then(if (tag.isNotEmpty()) Modifier.testTag(tag) else Modifier),
        ) {
            items(count) { i ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(100.dp)
                        .then(if (onItemClick != null) Modifier.clickable { onItemClick(i) } else Modifier)
                )
            }
        }

    /** 精确性：真实偏移 == 累计滚动量（容器只按整像素分配，所以是严格相等） */
    private fun assertConsistent(state: ConsecutiveState, realOffset: Float, msg: String = "") =
        assertEquals("累计滚动 == 真实偏移 $msg", realOffset, state.totalScrolled, 0.001f)

    // ---------------- 分配 ----------------

    @Test
    fun routing_containerFirst_thenListWhenPinned_exact() {
        val state = ConsecutiveState()
        val list = LazyListState()
        setContent {
            ConsecutiveColumn(state = state) {
                Block(300)
                List(list, 100)
                Block(500)
            }
        }
        rule.runOnIdle {
            assertEquals("列表高度被限制在一屏", vh, state.children[1].height)
            assertEquals(250f, state.dispatchRawDelta(250f))
            assertEquals("还没钉住：只滚容器", 250f, state.offset)
            assertEquals(0, listOffset(list))
            assertEquals(200f, state.dispatchRawDelta(200f))
            assertEquals("滚到钉住位置", 300f, state.offset)
            assertEquals("剩下的交给列表", 150, listOffset(list))
        }
        // 一路滚到底再滚回顶，距离一致，累计回到 0
        var down = 450f       // 上面已经滚了 250 + 200
        rule.runOnIdle { while (true) { val c = state.dispatchRawDelta(397f); if (c == 0f) break; down += c } }
        rule.runOnIdle {
            assertEquals("总距离 = 容器 800 + 列表 9000", 9800f, down)
            assertEquals(800f, state.offset)
            assertFalse(state.canScrollForward)
        }
        var up = 0f
        rule.runOnIdle { while (true) { val c = state.dispatchRawDelta(-397f); if (c == 0f) break; up -= c } }
        rule.runOnIdle {
            assertEquals(down, up)
            assertEquals(0f, state.offset)
            assertEquals(0, listOffset(list))
            assertEquals(0f, state.totalScrolled, 0.01f)
            assertFalse(state.canScrollBackward)
        }
    }

    @Test
    fun allChildTypes_scrollThroughAndBack_exact() {
        val state = ConsecutiveState()
        val list = LazyListState()
        val grid = LazyGridState()
        val staggered = LazyStaggeredGridState()
        lateinit var column: ScrollState
        setContent {
            column = rememberScrollState()
            ConsecutiveColumn(state = state) {
                Block(200)
                List(list, 40)
                Block(150)
                LazyVerticalGrid(GridCells.Fixed(3), state = grid, overscrollEffect = null,
                    modifier = Modifier.consecutiveScrollable(grid)) {
                    items(90) { Box(Modifier.height(100.dp)) }
                }
                LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(2), state = staggered, overscrollEffect = null,
                    modifier = Modifier.consecutiveScrollable(staggered)) {
                    items(60) { i -> Box(Modifier.height((80 + (i % 5) * 30).dp)) }
                }
                Column(Modifier.consecutiveScrollable(column).verticalScroll(column)) {
                    Block(3000)
                }
                Block(400)
            }
        }
        var down = 0f
        var guard = 0
        rule.runOnIdle { while (guard++ < 10_000) { val c = state.dispatchRawDelta(173f); if (c == 0f) break; down += c } }
        rule.runOnIdle {
            assertFalse("到底", state.canScrollForward)
            assertFalse("列表到底", list.canScrollForward)
            assertFalse("网格到底", grid.canScrollForward)
            assertFalse("瀑布流到底", staggered.canScrollForward)
            assertEquals("verticalScroll 到底", column.maxValue, column.value)
            // 容器 + 各子组件的内部滚动范围
            val expected = state.maxOffset + (4000 - vh) + (3000 - vh) + (3000 - vh)
            assertTrue("下滚距离 $down 覆盖了所有内容（至少 $expected）", down >= expected)
        }
        var up = 0f
        guard = 0
        rule.runOnIdle { while (guard++ < 10_000) { val c = state.dispatchRawDelta(-173f); if (c == 0f) break; up -= c } }
        rule.runOnIdle {
            assertEquals("来回距离一致", down, up, 0.01f)
            assertFalse(state.canScrollBackward)
            assertEquals(0f, state.totalScrolled, 0.01f)
        }
    }

    // ---------------- 吸顶 ----------------

    @Test
    fun sticky_staysOnTop_listPinsBelowIt_nextStickyPushesItUp() {
        val state = ConsecutiveState()
        val list = LazyListState()
        setContent {
            ConsecutiveColumn(state = state) {
                Block(300)
                Box(Modifier.fillMaxWidth().height(100.dp).testTag("s1").consecutiveSticky())
                List(list, 50, "list")
                Block(600)
                Box(Modifier.fillMaxWidth().height(80.dp).testTag("s2").consecutiveSticky())
                Block(2000)
            }
        }
        rule.runOnIdle {
            assertEquals("列表高度 = 一屏 - 吸顶高度", vh - 100, state.children[2].height)
            state.dispatchRawDelta(1000f)
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals("列表钉在吸顶下方：容器停在 400 - 100", 300f, state.offset)
            assertEquals(700, listOffset(list))
        }
        assertEquals(0f, rule.onNodeWithTag("s1").getUnclippedBoundsInRoot().top.value, 0.01f)
        assertEquals(100f, rule.onNodeWithTag("list").getUnclippedBoundsInRoot().top.value, 0.01f)
        // 列表滚完后继续：吸顶 2 把吸顶 1 顶上去
        rule.runOnIdle { while (list.canScrollForward) state.dispatchRawDelta(500f) }
        // s2 的自然位置是 300 + 100 + 900 + 600 = 1900；容器滚到 1850 时它在 50，吸顶 1 应该在 -50
        rule.runOnIdle { state.dispatchRawDelta(1850f - state.offset) }
        rule.waitForIdle()
        val s2 = rule.onNodeWithTag("s2").getUnclippedBoundsInRoot().top.value
        val s1 = rule.onNodeWithTag("s1").getUnclippedBoundsInRoot().top.value
        assertEquals("吸顶 1 被吸顶 2 顶上去，紧贴在它上方", s2 - 100f, s1, 0.01f)
    }

    // ---------------- 手势 ----------------

    @Test
    fun dragOnHeader_andOnList_stayExact_listWaitsUntilPinned() {
        val state = ConsecutiveState()
        val list = LazyListState()
        setContent {
            ConsecutiveColumn(state = state) {
                Block(300, "header")
                List(list, 100, "list")
                Block(500)
            }
        }
        // 在列表上（还没钉住）慢慢往上拖 200：容器先滚，列表不动
        rule.onNodeWithTag("list").performTouchInput {
            swipe(Offset(500f, 500f), Offset(500f, 300f), durationMillis = 2000)
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertTrue("容器滚动了：${state.offset}", state.offset > 100f)
            assertEquals("列表在钉住之前不会自己滚", 0, listOffset(list))
            assertConsistent(state, state.offset + listOffset(list))
        }
        // 继续在列表上拖 600：先到钉住位置，再滚列表
        rule.onNodeWithTag("list").performTouchInput {
            swipe(Offset(500f, 650f), Offset(500f, 50f), durationMillis = 3000)
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals("钉住", 300f, state.offset)
            assertTrue("列表滚动了", listOffset(list) > 0)
            assertConsistent(state, state.offset + listOffset(list))
        }
        // 反向拖回去
        rule.onNodeWithTag("list").performTouchInput {
            swipe(Offset(500f, 50f), Offset(500f, 950f), durationMillis = 3000)
        }
        rule.waitForIdle()
        rule.runOnIdle { assertConsistent(state, state.offset + listOffset(list), "反向后") }
    }

    @Test
    fun flingFromHeader_continuesIntoList_oneTrajectory_exact() {
        val state = ConsecutiveState()
        val list = LazyListState()
        setContent {
            ConsecutiveColumn(state = state) {
                Block(300, "header")
                List(list, 200)
                Block(500)
            }
        }
        rule.onNodeWithTag("header").performTouchInput {
            swipe(Offset(500f, 280f), Offset(500f, 20f), durationMillis = 60)
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals("惯性越过了头部，停在钉住位置", 300f, state.offset)
            assertTrue("惯性继续进入列表：${listOffset(list)}", listOffset(list) > 500)
            assertConsistent(state, state.offset + listOffset(list))
            assertFalse(state.isScrollInProgress)
        }
    }

    @Test
    fun flingFromList_continuesPastItsEnd_intoContainer() {
        val state = ConsecutiveState()
        val list = LazyListState()
        setContent {
            ConsecutiveColumn(state = state) {
                Block(300)
                List(list, 30, "list")
                Block(800)
            }
        }
        rule.runOnIdle { state.dispatchRawDelta(300f + 1800f) }    // 钉住，列表还剩 200 可滚
        rule.onNodeWithTag("list").performTouchInput {
            swipe(Offset(500f, 900f), Offset(500f, 600f), durationMillis = 60)
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertFalse("列表滚到了末尾", list.canScrollForward)
            assertTrue("惯性越过列表末尾，继续滚动容器：${state.offset}", state.offset > 300f)
            assertConsistent(state, state.offset + listOffset(list))
        }
    }

    @Test
    fun tapDuringFling_stopsIt_withoutClicking() {
        val state = ConsecutiveState()
        val list = LazyListState()
        var clicks = 0
        setContent {
            ConsecutiveColumn(state = state) {
                Block(300, "header")
                List(list, 500, "list") { clicks++ }
                Block(500)
            }
        }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("header").performTouchInput {
            swipe(Offset(500f, 280f), Offset(500f, 20f), durationMillis = 50)
        }
        rule.mainClock.advanceTimeBy(200)
        val during = rule.runOnIdle { state.offset + listOffset(list) }
        assertTrue("正在惯性中", during > 0f)
        rule.onNodeWithTag("list").performTouchInput {
            down(Offset(500f, 500f)); up()
        }
        rule.mainClock.advanceTimeBy(100)
        val stoppedAt = rule.runOnIdle { state.offset + listOffset(list) }
        rule.mainClock.advanceTimeBy(1000)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals("按下后惯性停止", stoppedAt, state.offset + listOffset(list), 0.5f)
            assertEquals("惯性中按下不触发点击", 0, clicks)
        }
        // 静止时点击正常
        rule.onNodeWithTag("list").performTouchInput { down(Offset(500f, 500f)); up() }
        rule.waitForIdle()
        assertEquals(1, clicks)
    }

    /** 随机位置、随机方向的拖动和快速划动：每一步之后累计值都等于真实偏移，回到顶部时是 0 */
    @Test
    fun crazyScrolling_reportedTotalAlwaysEqualsRealOffset() {
        val state = ConsecutiveState()
        val a = LazyListState()
        val b = LazyListState()
        lateinit var column: ScrollState
        setContent {
            column = rememberScrollState()
            ConsecutiveColumn(state = state) {
                Block(300)
                List(a, 50)
                Block(200)
                Column(Modifier.consecutiveScrollable(column).verticalScroll(column)) { Block(2500) }
                List(b, 60)
                Block(400)
            }
        }
        fun real() = state.offset + listOffset(a) + column.value + listOffset(b)
        val rnd = java.util.Random(2026)
        repeat(120) { step ->
            val x = 300f + rnd.nextInt(500)
            val startY = 100f + rnd.nextInt(800)
            val up = rnd.nextInt(10) < 6
            val fling = rnd.nextInt(3) == 0
            val dist = (if (fling) 200 + rnd.nextInt(300) else 30 + rnd.nextInt(400)).toFloat()
            val endY = (if (up) startY - dist else startY + dist).coerceIn(5f, 995f)
            rule.onRoot().performTouchInput {
                swipe(Offset(x, startY), Offset(x, endY), durationMillis = if (fling) 50L else 1500L)
            }
            rule.waitForIdle()
            rule.runOnIdle { assertConsistent(state, real(), "第 $step 次操作后") }
        }
        rule.runOnIdle { while (state.dispatchRawDelta(-1000f) != 0f) Unit }
        rule.runOnIdle {
            assertEquals(0f, real())
            assertEquals("回到顶部后累计值是 0", 0f, state.totalScrolled, 0.001f)
        }
    }

    /** 按在列表上拖动 / 惯性时（由列表自己处理手势），整体状态也是“正在滚动” */
    @Test
    fun isScrollInProgress_coversDragsAndFlingsHandledByChildren() {
        val state = ConsecutiveState()
        val list = LazyListState()
        setContent {
            ConsecutiveColumn(state = state) {
                Block(300, "header")
                List(list, 200, "list")
                Block(500)
            }
        }
        rule.mainClock.autoAdvance = false
        fun inProgress() = rule.runOnIdle { state.isScrollInProgress }
        assertFalse("静止", inProgress())

        // 在列表上按住拖动（还没松手）
        rule.onNodeWithTag("list").performTouchInput { down(Offset(500f, 600f)); moveBy(Offset(0f, -100f)); moveBy(Offset(0f, -100f)) }
        rule.mainClock.advanceTimeByFrame()
        assertTrue("在列表上拖动中", inProgress())
        // 快速松手 → 惯性
        rule.onNodeWithTag("list").performTouchInput { moveBy(Offset(0f, -150f)); up() }
        rule.mainClock.advanceTimeBy(100)
        assertTrue("列表惯性中", inProgress())
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertFalse("惯性结束后回到静止", inProgress())

        // 在头部（普通组件）上拖动：由容器自己处理，同样是“正在滚动”
        rule.runOnIdle { state.requestScrollToChild(0) }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("header").performTouchInput { down(Offset(500f, 250f)); moveBy(Offset(0f, -60f)); moveBy(Offset(0f, -60f)) }
        rule.mainClock.advanceTimeByFrame()
        assertTrue("在头部拖动中", inProgress())
        rule.onNodeWithTag("header").performTouchInput { up() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertFalse(inProgress())
    }

    // ---------------- 跳转 ----------------

    @Test
    fun scrollToChild_keepsContentContinuous() {
        val state = ConsecutiveState()
        val a = LazyListState()
        val b = LazyListState()
        setContent {
            ConsecutiveColumn(state = state) {
                Block(300)
                List(a, 60)
                Block(200)
                List(b, 60)
                Block(500)
            }
        }
        rule.runOnIdle { assertEquals(7000f, state.dispatchRawDelta(7000f)) }
        rule.runOnIdle { assertTrue(listOffset(b) > 0) }
        rule.runOnIdle { state.requestScrollToChild(0) }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals(0f, state.offset)
            assertEquals("仍在屏幕上的列表 A 回到开头", 0, listOffset(a))
            assertEquals("列表 B 回到开头", 0, listOffset(b))
        }
        rule.runOnIdle { state.requestScrollToChild(3) }
        rule.waitForIdle()
        rule.runOnIdle {
            assertFalse("跳到 B：A 在末尾", a.canScrollForward)
            assertEquals("B 在开头", 0, listOffset(b))
            assertEquals("B 钉住", state.children[3].pin.toFloat(), state.offset)
        }
    }

    // ---------------- 布局变化 / 状态恢复 ----------------

    @Test
    fun headerHeightChange_keepsPinnedListPinned() {
        val state = ConsecutiveState()
        val list = LazyListState()
        var headerHeight by mutableIntStateOf(300)
        setContent {
            ConsecutiveColumn(state = state) {
                Block(headerHeight)
                List(list, 100)
                Block(500)
            }
        }
        rule.runOnIdle { state.dispatchRawDelta(1000f) }
        rule.runOnIdle {
            assertEquals(300f, state.offset)
            assertEquals(700, listOffset(list))
            headerHeight = 500
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals("头部变高后，列表仍然钉住", 500f, state.offset)
            assertEquals("列表内部位置不变", 700, listOffset(list))
            assertTrue(abs(state.dispatchRawDelta(100f) - 100f) < 0.01f)
            assertEquals("继续滚动的是列表", 800, listOffset(list))
        }
    }

    @Test
    fun stateRestoration_restoresContainerOffset() {
        val tester = StateRestorationTester(rule)
        lateinit var state: ConsecutiveState
        tester.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(vw.dp, vh.dp)) {
                    state = rememberConsecutiveState()
                    ConsecutiveColumn(state = state) {
                        Block(2000)
                        Block(2000)
                    }
                }
            }
        }
        rule.runOnIdle { state.dispatchRawDelta(1234f) }
        tester.emulateSavedInstanceStateRestore()
        rule.runOnIdle { assertEquals(1234f, state.offset) }
    }
}
