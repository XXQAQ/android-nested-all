package com.xq.nested.consecutive

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration
import kotlin.math.abs

/**
 * 用真实的 Android 框架代码（Robolectric）验证 ConsecutiveLayout 的协调逻辑：
 * - 滚动距离精确分配：每一步整体内容的偏移变化 == 消费量，跨越多个子控件边界也不丢、不多；
 * - 钉住 / 吸顶 / 布局变化时锚点不动；
 * - 拖动不能自己处理触摸的区域（容器接管）和拖动 RecyclerView（RecyclerView 原生处理 + 嵌套滑动）
 *   时，内容与手指严格同步；
 * - 惯性滚动交接给 RecyclerView 的原生 fling，并且整体位移与回调累计值一致。
 *
 * “整体内容偏移”= 容器 scrollY + 各可滚动子控件的内部偏移，用 item 的真实高度精确计算（不用估算值）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ConsecutiveLayoutTest {

    private lateinit var activity: Activity
    private val w = 1080
    private val h = 1000

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    // ---------------- 工具 ----------------

    private class FixedAdapter(val heights: IntArray) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = heights.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(View(parent.context)) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            holder.itemView.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heights[position])
        }
    }

    private fun recycler(heights: IntArray) = RecyclerView(activity).apply {
        layoutManager = LinearLayoutManager(activity)
        itemAnimator = null
        adapter = FixedAdapter(heights)
    }

    private fun block(height: Int) = View(activity).apply {
        layoutParams = ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
    }

    private fun lp(height: Int = ViewGroup.LayoutParams.WRAP_CONTENT, sticky: Boolean = false) =
        ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply { isSticky = sticky }

    private fun nestedScrollView(contentHeight: Int) = NestedScrollView(activity).apply {
        // NestedScrollView 用 UNSPECIFIED 测量内容，内容需要自己有高度（只写在 LayoutParams 里的高度会被忽略）
        addView(View(activity).apply { minimumHeight = contentHeight },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun attach(layout: ConsecutiveLayout): ConsecutiveLayout {
        activity.setContentView(layout, FrameLayout.LayoutParams(w, h))
        layoutPass(layout)
        return layout
    }

    private fun layoutPass(layout: ConsecutiveLayout) {
        idle()
        layout.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        layout.layout(0, 0, w, h)
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** RecyclerView 的精确内部偏移（固定高度 item：第一个可见项之前的高度和 - 它的 top） */
    private fun rvOffset(rv: RecyclerView): Int {
        if (rv.childCount == 0) return 0
        val first = rv.getChildAt(0)
        val pos = rv.getChildAdapterPosition(first)
        val heights = (rv.adapter as FixedAdapter).heights
        var sum = 0
        for (i in 0 until pos) sum += heights[i]
        return sum - first.top + rv.paddingTop
    }

    private fun offsetOf(v: View): Int = when (v) {
        is RecyclerView -> rvOffset(v)
        is NestedScrollView -> v.scrollY
        else -> 0
    }

    private fun contentOffset(layout: ConsecutiveLayout): Int {
        var total = layout.scrollY
        for (i in 0 until layout.childCount) total += offsetOf(layout.getChildAt(i))
        return total
    }

    private fun contentLength(heights: IntArray) = heights.sum()

    private fun varHeights(n: Int, base: Int, mod: Int, mul: Int) = IntArray(n) { base + (it * mul) % mod }

    /** 按固定步长一路滚到头再滚回来，检查每一步整体偏移变化 == 消费量 */
    private fun assertExactRoundTrip(layout: ConsecutiveLayout, step: Int, expectedTotal: Int, onStep: () -> Unit = {}) {
        var offset = contentOffset(layout)
        assertEquals(0, offset)
        var guard = 0
        while (guard++ < 100_000) {
            val consumed = layout.scrollContentBy(step)
            val now = contentOffset(layout)
            assertEquals("向下第 $guard 步：偏移变化必须等于消费量", offset + consumed, now)
            offset = now
            onStep()
            if (consumed < step) break
        }
        assertEquals("滚到底时的整体偏移", expectedTotal, offset)
        assertTrue(layout.isScrollBottom())
        assertEquals(0, layout.scrollContentBy(step))

        guard = 0
        while (guard++ < 100_000) {
            val consumed = layout.scrollContentBy(-step)
            val now = contentOffset(layout)
            assertEquals("向上第 $guard 步：偏移变化必须等于消费量", offset + consumed, now)
            offset = now
            onStep()
            if (consumed > -step) break
        }
        assertEquals(0, offset)
        assertTrue(layout.isScrollTop())
        assertEquals(0, layout.scrollY)
    }

    // ---------------- 测试 ----------------

    @Test
    fun scrollableChildIsCappedToViewport_andRangeIsExact() {
        val rv = recycler(IntArray(100) { 100 })
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rv, lp())
            addView(block(500))
        }
        attach(layout)
        assertEquals("可滚动子控件最高一屏", h, rv.height)
        assertTrue(layout.isScrollTop())
        assertTrue(layout.canScrollVertically(1))
        assertExactRoundTrip(layout, 37, 300 + 100 * 100 + 500 - h)
    }

    @Test
    fun variableHeights_multipleScrollers_sticky_exactInBothDirections() {
        val hA = varHeights(60, 40, 170, 53)
        val hB = varHeights(80, 30, 200, 71)
        val rvA = recycler(hA)
        val rvB = recycler(hB)
        val sticky = block(120).apply { layoutParams = lp(120, sticky = true) }
        val nsv = nestedScrollView(3000)
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(200))
            addView(rvA, lp())
            addView(sticky)
            addView(nsv, lp())
            addView(rvB, lp())
            addView(block(300))
        }
        attach(layout)
        assertEquals(h, rvA.height)
        assertEquals("吸顶 View 下方的可滚动子控件高度 = 一屏 - 吸顶高度", h - 120, rvB.height)
        assertEquals(h - 120, nsv.height)

        val expected = 200 + contentLength(hA) + 120 + 3000 + contentLength(hB) + 300 - h
        val check = {
            // 吸顶：贴在可视区顶部
            val stickyVisualTop = sticky.top + sticky.translationY.toInt()
            assertEquals(maxOf(sticky.top, layout.scrollY), stickyVisualTop)
            // 内部有偏移（正在滚动中间）的子控件必须是钉住的
            if (rvOffset(rvA) in 1 until (contentLength(hA) - rvA.height)) assertEquals(layout.scrollY, rvA.top)
            if (nsv.scrollY in 1 until (3000 - nsv.height)) assertEquals(layout.scrollY + 120, nsv.top)
            if (rvOffset(rvB) in 1 until (contentLength(hB) - rvB.height)) assertEquals(layout.scrollY + 120, rvB.top)
        }
        assertExactRoundTrip(layout, 53, expected, check)
        // 大步长：一次跨越多个子控件的边界
        assertExactRoundTrip(layout, 777, expected, check)
        assertExactRoundTrip(layout, 5000, expected, check)
    }

    @Test
    fun layoutChangeAbove_keepsPinnedChildAndVisibleContentInPlace() {
        val hB = varHeights(80, 30, 200, 71)
        val header = block(200)
        val rvB = recycler(hB)
        val sticky = block(120).apply { layoutParams = lp(120, sticky = true) }
        val layout = ConsecutiveLayout(activity).apply {
            addView(header)
            addView(sticky)
            addView(rvB, lp())
            addView(block(300))
        }
        attach(layout)
        // 滚到 rvB 钉住、内部滚了一段
        layout.scrollContentBy(200 + 1500)
        assertEquals(layout.scrollY + 120, rvB.top)
        val inner = rvOffset(rvB)
        assertTrue(inner > 0)

        // 上方的头部变高 300
        header.layoutParams = header.layoutParams.apply { height = 500 }
        header.requestLayout()
        layoutPass(layout)

        assertEquals("rvB 仍然钉在吸顶 View 下方", layout.scrollY + 120, rvB.top)
        assertEquals("rvB 内部位置不变 = 正在看的内容没有跳动", inner, rvOffset(rvB))
    }

    @Test
    fun layoutChangeAbove_whenAnchorIsPlainChild_keepsItInPlace() {
        val header = block(400)
        val middle = block(2000)
        val layout = ConsecutiveLayout(activity).apply {
            addView(header)
            addView(middle)
            addView(block(2000))
        }
        attach(layout)
        layout.scrollContentBy(1000)   // 可视区顶部落在 middle 内部 600 处
        val before = middle.top - layout.scrollY
        header.layoutParams = header.layoutParams.apply { height = 100 }
        header.requestLayout()
        layoutPass(layout)
        assertEquals(before, middle.top - layout.scrollY)
    }

    private var eventTime = 0L

    private fun touch(layout: ConsecutiveLayout, action: Int, x: Float, y: Float) {
        eventTime += 1000   // 每个事件间隔 1 秒：速度很小，不触发惯性
        val ev = MotionEvent.obtain(0, eventTime, action, x, y, 0)
        layout.dispatchTouchEvent(ev)
        ev.recycle()
    }

    /** 在 startY 按下，每步 step 移动 steps 次，每一步检查内容 == 手指位移 - slop */
    private fun dragAndCheck(layout: ConsecutiveLayout, startY: Float, step: Float, steps: Int, base: Int) {
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        var y = startY
        touch(layout, MotionEvent.ACTION_DOWN, 500f, y)
        repeat(steps) {
            y += step
            touch(layout, MotionEvent.ACTION_MOVE, 500f, y)
            val finger = abs((y - startY).toInt())
            val moved = if (finger > slop) finger - slop else 0
            val expected = if (step < 0) base + moved else maxOf(0, base - moved)
            assertEquals("第 ${it + 1} 步：内容与手指同步", expected, contentOffset(layout))
        }
        touch(layout, MotionEvent.ACTION_UP, 500f, y)
    }

    @Test
    fun dragOnPlainChild_containerTakesOver_contentFollowsFingerExactly() {
        val rv = recycler(IntArray(100) { 100 })
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(600).apply { isClickable = true })   // 可点击：按下被它消费，容器走“拦截”路径
            addView(rv, lp())
            addView(block(500))
        }
        attach(layout)
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        // 在头部按下，向上拖 540：容器接管
        dragAndCheck(layout, 580f, -10f, 54, 0)
        assertEquals(540 - slop, layout.scrollY)
    }

    @Test
    fun scrollToChild_backToHeader_resetsListThatStaysVisible() {
        // 列表就在头部下方，跳回头部后它仍然在屏幕上（不会被“屏幕外归位”处理），它内部的偏移也必须清掉
        val rvA = recycler(IntArray(60) { 100 })
        val rvB = recycler(IntArray(60) { 100 })
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rvA, lp())
            addView(block(200))
            addView(rvB, lp())
            addView(block(500))
        }
        attach(layout)
        assertEquals(7000, layout.scrollContentBy(7000))       // A 滚到末尾，B 滚了一部分
        assertTrue(rvOffset(rvB) > 0)
        layout.scrollToChild(layout.getChildAt(0))
        idle()
        assertEquals(0, layout.scrollY)
        assertEquals("仍在屏幕上的列表 A 回到开头", 0, rvOffset(rvA))
        assertEquals("列表 B 回到开头", 0, rvOffset(rvB))
        assertEquals("内容连续：整体偏移是 0", 0, contentOffset(layout))

        // 跳到 B：它前面的 A 在末尾，B 在开头
        layout.scrollContentBy(-1)
        layout.scrollToChild(rvB)
        idle()
        assertFalse("A 在末尾", rvA.canScrollVertically(1))
        assertEquals("B 在开头", 0, rvOffset(rvB))
    }

    @Test
    fun dragOnListWithNestedScrollingDisabled_containerDrivesItExactly() {
        // 关闭了嵌套滑动的列表无法和容器协调：由容器接管手势并精确驱动它
        val rv = recycler(IntArray(30) { 100 }).apply { isNestedScrollingEnabled = false }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rv, lp())
            addView(block(500))
        }
        attach(layout)
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        // 在列表上按下（还没钉住），向上拖 900：容器先滚到钉住位置，再驱动列表
        dragAndCheck(layout, 950f, -10f, 90, 0)
        assertEquals("列表钉住", 300, layout.scrollY)
        assertEquals(900 - slop - 300, rvOffset(rv))
        // 反向拖回 940：先列表回到顶部，再容器回到顶部
        dragAndCheck(layout, 50f, 10f, 94, 900 - slop)
        assertEquals(0, layout.scrollY)
        assertEquals(0, rvOffset(rv))
    }

    @Test
    fun webViewAndFrameworkScrollView_areTreatedAsPlainViews() {
        // 不再兼容：框架 ScrollView、WebView 按普通控件处理，不限制高度、不驱动它们内部滚动
        val sv = android.widget.ScrollView(activity).apply {
            addView(View(activity).apply { minimumHeight = 3000 },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(sv, ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(block(500))
        }
        attach(layout)
        assertEquals("ScrollView 被撑到完整内容高度", 3000, sv.height)
        assertEquals(2000, layout.scrollContentBy(2000))
        assertEquals("整体滚过去，容器自己滚动", 2000, layout.scrollY)
        assertEquals("ScrollView 内部不滚动", 0, sv.scrollY)
        assertTrue(ScrollTarget.create(android.webkit.WebView(activity)) == null)
        assertTrue(ScrollTarget.create(sv) == null)
    }

    @Test
    fun dragOnRecyclerView_handledNatively_nestedScrollingKeepsContentInSync() {
        val rv = recycler(IntArray(100) { 100 })
        var rvSawDrag = false
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) rvSawDrag = true
            }
        })
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rv, lp())
            addView(block(500))
        }
        attach(layout)
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        // 在 rv 上按下（rv 还没钉住），向上拖 900：先由容器在预滚动阶段把 rv 送到钉住位置，再由 rv 自己滚。
        // 手指始终在屏幕内（RecyclerView 用 (int)(y + 0.5f) 取整，手指移出顶部变成负坐标时它自己会差 1px）
        var y = 950f
        touch(layout, MotionEvent.ACTION_DOWN, 500f, y)
        repeat(90) {
            y -= 10f
            touch(layout, MotionEvent.ACTION_MOVE, 500f, y)
            val finger = (950 - y).toInt()
            val expected = if (finger > slop) finger - slop else 0
            assertEquals("第 ${it + 1} 步：内容与手指同步", expected, contentOffset(layout))
        }
        touch(layout, MotionEvent.ACTION_UP, 500f, y)
        assertTrue("拖动由 RecyclerView 原生处理（容器没有拦截）", rvSawDrag)
        assertEquals("内容移动 = 手指移动 - touchSlop", 900 - slop, contentOffset(layout))
        assertEquals(300, layout.scrollY)

        // 反向拖回 940：先由 rv 滚回顶部，再由容器滚动，最后停在 0
        y = 50f
        touch(layout, MotionEvent.ACTION_DOWN, 500f, y)
        repeat(94) {
            y += 10f
            touch(layout, MotionEvent.ACTION_MOVE, 500f, y)
        }
        touch(layout, MotionEvent.ACTION_UP, 500f, y)
        assertEquals(0, contentOffset(layout))
        assertTrue(layout.isScrollTop())
    }

    /**
     * RecyclerView 是否安排了预取：GapWorker.postFromTraversal 会把滚动方向写进 mPrefetchRegistry.mPrefetchDy。
     * （JVM 里没有真正的绘制，GapWorker 不会真的执行预取，所以检查“安排”这一步）
     */
    private fun prefetchDy(rv: RecyclerView): Int {
        val regField = RecyclerView::class.java.getDeclaredField("mPrefetchRegistry").apply { isAccessible = true }
        val reg = regField.get(rv)
        val dyField = reg.javaClass.getDeclaredField("mPrefetchDy").apply { isAccessible = true }
        return dyField.getInt(reg)
    }

    private fun countingRecycler(heights: IntArray) = recycler(heights)

    @Test
    fun nestedScrollBy_schedulesPrefetch_butPlainScrollByDoesNot() {
        val viaNested = recycler(IntArray(100) { 100 })
        val viaPlain = recycler(IntArray(100) { 100 })
        val layout = ConsecutiveLayout(activity).apply {
            addView(viaNested, lp(500))
            addView(viaPlain, lp(500))
        }
        attach(layout)
        viaPlain.scrollBy(0, 300)
        assertEquals("普通 scrollBy 不会安排预取（这正是原版 ConsecutiveScrollerLayout 惯性掉帧的原因）", 0, prefetchDy(viaPlain))
        // 容器驱动列表时用的是 nestedScrollBy
        layout.scrollContentBy(300)
        assertTrue("容器驱动列表时安排了预取", prefetchDy(viaNested) > 0)
    }

    /** 跑完惯性：每帧对比整体位移与“同初速度、不中断的 OverScroller”，必须逐帧完全一致 */
    private fun runFlingAndCompareWithSingleTrajectory(layout: ConsecutiveLayout, velocity: Int, startOffset: Int): Int {
        val maxV = ViewConfiguration.get(activity).scaledMaximumFlingVelocity
        val ref = android.widget.OverScroller(activity)
        ref.fling(0, 0, 0, velocity.coerceIn(-maxV, maxV), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
        layout.fling(velocity)
        var last = startOffset
        var frames = 0
        var reachedEnd = false
        repeat(900) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            ref.computeScrollOffset()
            layout.computeScroll()      // JVM 里没有真正的绘制，手动驱动容器的惯性
            val now = contentOffset(layout)
            if (!reachedEnd) {
                if (layout.isScrollBottom()) reachedEnd = true
                else {
                    assertEquals("第 $it 帧：整条链的位置 == 单条惯性轨迹", startOffset + ref.currY, now)
                    frames++
                }
            }
            last = now
        }
        assertTrue("至少比较了足够多的帧", frames > 20)
        return last
    }

    @Test
    fun fling_acrossLists_isOneContinuousTrajectory_withPrefetch() {
        val rvA = countingRecycler(IntArray(30) { 100 })      // 内部可滚 2000
        val rvB = countingRecycler(IntArray(400) { 80 })
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(400))
            addView(rvA, lp())
            addView(block(600))
            addView(rvB, lp())
            addView(block(400))
        }
        attach(layout)
        var reported = 0
        layout.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
            override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                reported += dy
            }
        })
        var listFlungItself = false
        val stateWatcher = object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_SETTLING) listFlungItself = true
            }
        }
        rvA.addOnScrollListener(stateWatcher)
        rvB.addOnScrollListener(stateWatcher)

        val last = runFlingAndCompareWithSingleTrajectory(layout, 20000, 0)
        idle()
        assertFalse("没有交接给列表自己的 fling（不会重启惯性曲线）", listFlungItself)
        // 列表B 钉住的整体位置 = 400（头部）+ 2000（列表A内部）+ 1000（列表A本身）+ 600（中间块）
        assertTrue("越过了整个列表A和中间的块，进入了列表B：$last", last > 400 + 2000 + 1000 + 600)
        assertTrue("容器驱动列表A时安排了预取", prefetchDy(rvA) > 0)
        assertTrue("容器驱动列表B时安排了预取", prefetchDy(rvB) > 0)
        assertEquals("回调累计的滚动量 == 实际整体偏移", last, reported)
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
    }

    @Test
    fun touchFlingReleasedOnList_isTakenOverByContainer_fromTheStart() {
        val rvA = countingRecycler(IntArray(15) { 100 })     // 内部可滚 500
        val rvB = countingRecycler(IntArray(300) { 80 })
        val layout = ConsecutiveLayout(activity).apply {
            addView(rvA, lp())
            addView(block(300))
            addView(rvB, lp())
        }
        attach(layout)
        var reported = 0
        layout.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
            override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                reported += dy
            }
        })
        var listFlungItself = false
        val stateWatcher = object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_SETTLING) listFlungItself = true
            }
        }
        rvA.addOnScrollListener(stateWatcher)
        rvB.addOnScrollListener(stateWatcher)

        // 在 rvA 上快速向上划：拖动由 rvA 原生处理，松手时的惯性被容器在 onNestedPreFling 接管
        val downTime = SystemClock.uptimeMillis()
        var t = downTime
        var y = 900f
        fun ev(action: Int) {
            val e = MotionEvent.obtain(downTime, t, action, 500f, y, 0)
            layout.dispatchTouchEvent(e)
            e.recycle()
        }
        ev(MotionEvent.ACTION_DOWN)
        repeat(8) {
            t += 10; y -= 80f
            ev(MotionEvent.ACTION_MOVE)
        }
        t += 10
        ev(MotionEvent.ACTION_UP)
        val afterDrag = contentOffset(layout)
        assertEquals("拖动阶段：回调累计 == 实际偏移", afterDrag, reported)
        assertEquals("松手后由容器做惯性", ConsecutiveLayout.SCROLL_STATE_SETTLING, layout.scrollState)

        // 松手时容器的这一次惯性已经规划好了总距离（OverScroller.finalY）。
        // 如果整条链真的只有一条轨迹，最后整体移动的距离必须正好等于它；中途任何一次“重启惯性”都会让它偏离 5%～11%
        val scrollerField = ConsecutiveLayout::class.java.getDeclaredField("scroller").apply { isAccessible = true }
        val planned = (scrollerField.get(layout) as android.widget.OverScroller).finalY
        assertTrue("规划了有意义的惯性距离：$planned", planned > 1000)

        var last = afterDrag
        repeat(900) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            layout.computeScroll()
            val now = contentOffset(layout)
            assertTrue("惯性必须单调前进：$last -> $now", now >= last)
            last = now
        }
        idle()
        assertFalse("没有到达整体末尾（否则距离会被截断）", layout.isScrollBottom())
        assertEquals("松手后的惯性距离 == 单条轨迹规划的距离（跨越了列表A末尾、中间块、列表B）", planned, last - afterDrag)
        assertFalse("列表没有自己 fling", listFlungItself)
        assertTrue("越过了 rvA 和中间的块", last > 500 + 300)
        assertTrue("容器驱动列表B时安排了预取", prefetchDy(rvB) > 0)
        assertEquals("整个链条：回调累计 == 实际偏移", last, reported)
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
    }

    @Test
    fun fling_acrossNestedScrollView_isOneContinuousTrajectory() {
        val nsv = nestedScrollView(1500)       // 内部可滚 500
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(400))
            addView(nsv, lp())
            addView(block(30000))
        }
        attach(layout)
        var reported = 0
        layout.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
            override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                reported += dy
            }
        })
        val last = runFlingAndCompareWithSingleTrajectory(layout, 12000, 0)
        idle()
        assertEquals("NestedScrollView 滚到了末尾", 500, nsv.scrollY)
        assertTrue("越过了 NestedScrollView", layout.scrollY > nsv.top)
        assertEquals("回调累计 == 实际偏移", last, reported)
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
    }


    @Test
    fun dragOnStuckStickyHeader_drivesPinnedListBelowExactly() {
        val hB = varHeights(80, 30, 200, 71)
        val sticky = block(120).apply { layoutParams = lp(120, sticky = true) }
        val rvB = recycler(hB)
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(400))
            addView(sticky)
            addView(rvB, lp())
        }
        attach(layout)
        layout.scrollContentBy(400 + 1000)   // 吸顶 View 贴在顶部，rvB 钉住并内部滚了 1000
        assertEquals(layout.scrollY, sticky.top + sticky.translationY.toInt())
        assertEquals(1000, rvOffset(rvB))
        val base = contentOffset(layout)
        // 在吸顶 View 上（y=60）按下向下拖：命中的是平移后的吸顶 View，由容器驱动 rvB 往回滚
        dragAndCheck(layout, 60f, 10f, 80, base)
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        assertEquals(1000 - (800 - slop), rvOffset(rvB))
        assertEquals("rvB 仍然钉住", layout.scrollY + 120, rvB.top)
    }

    @Test
    fun canScrollVertically_isExactAtBothEnds() {
        val rv = recycler(IntArray(30) { 100 })
        val layout = ConsecutiveLayout(activity).apply {
            addView(rv, lp())
        }
        attach(layout)
        assertFalse(layout.canScrollVertically(-1))
        assertTrue(layout.canScrollVertically(1))
        layout.scrollContentBy(10_000)
        assertTrue(layout.canScrollVertically(-1))
        assertFalse(layout.canScrollVertically(1))
        assertEquals(3000 - h, contentOffset(layout))
    }

    @Test
    fun scrollToChild_thenChildrenAboveAreMovedToTheirEnd() {
        val rvA = recycler(IntArray(50) { 100 })
        val target = block(300)
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(200))
            addView(rvA, lp())
            addView(target)
            addView(block(3000))
        }
        attach(layout)
        assertTrue(rvA.canScrollVertically(1))
        layout.scrollToChild(target)
        assertEquals(target.top, layout.scrollY)
        layoutPass(layout)
        assertFalse("跳过的 rvA 在屏幕外被归位到末尾，往回滚时内容连续", rvA.canScrollVertically(1))

        // 往回滚：rvA 从末尾开始滚回开头，整体偏移变化依然精确
        var offset = contentOffset(layout)
        while (true) {
            val c = layout.scrollContentBy(-91)
            val now = contentOffset(layout)
            assertEquals(offset + c, now)
            offset = now
            if (c == 0) break
        }
        assertEquals(0, offset)
    }
}
