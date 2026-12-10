package com.xq.nested.consecutive

import android.app.Activity
import android.os.Looper
import android.os.Parcelable
import android.os.SystemClock
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.NestedScrollingParent3
import androidx.core.view.NestedScrollingParentHelper
import androidx.core.view.ViewCompat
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

/** 边界情况：padding、margin、GONE、数据变化、内容不足一屏、多指、点击、状态保存、外层嵌套父布局、横向手势等 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ConsecutiveLayoutEdgeCaseTest {

    private lateinit var activity: Activity
    private val w = 1080
    private val h = 1000
    private val slop by lazy { ViewConfiguration.get(activity).scaledTouchSlop }

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    // ---------------- 工具 ----------------

    private class FixedAdapter(var heights: MutableList<Int>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = heights.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(View(parent.context)) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            holder.itemView.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heights[position])
        }
    }

    private fun recycler(n: Int, itemH: Int) = RecyclerView(activity).apply {
        layoutManager = LinearLayoutManager(activity)
        itemAnimator = null
        adapter = FixedAdapter(MutableList(n) { itemH })
    }

    private fun block(height: Int, clickable: Boolean = false) = View(activity).apply {
        layoutParams = ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
        isClickable = clickable
    }

    private fun lp(height: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0, bottom: Int = 0) =
        ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply {
            topMargin = top; bottomMargin = bottom
        }

    private fun attach(layout: ConsecutiveLayout, root: ViewGroup? = null): ConsecutiveLayout {
        if (root == null) activity.setContentView(layout, FrameLayout.LayoutParams(w, h))
        else activity.setContentView(root, FrameLayout.LayoutParams(w, h))
        layoutPass(layout)
        return layout
    }

    private fun layoutPass(layout: ConsecutiveLayout) {
        idle()
        layout.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        layout.layout(layout.left, layout.top, layout.left + w, layout.top + h)
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun rvOffset(rv: RecyclerView): Int {
        if (rv.childCount == 0) return 0
        val first = rv.getChildAt(0)
        val pos = rv.getChildAdapterPosition(first)
        val heights = (rv.adapter as FixedAdapter).heights
        var sum = 0
        for (i in 0 until pos) sum += heights[i]
        return sum - first.top + rv.paddingTop
    }

    private fun contentOffset(layout: ConsecutiveLayout): Int {
        var total = layout.scrollY
        for (i in 0 until layout.childCount) {
            val v = layout.getChildAt(i)
            total += when (v) {
                is RecyclerView -> rvOffset(v)
                is NestedScrollView -> v.scrollY
                else -> 0
            }
        }
        return total
    }

    private fun roundTrip(layout: ConsecutiveLayout, step: Int): Int {
        var offset = contentOffset(layout)
        var total = 0
        while (true) {
            val c = layout.scrollContentBy(step)
            val now = contentOffset(layout)
            assertEquals("向下：偏移变化 == 消费量", offset + c, now)
            offset = now; total += c
            if (c < step) break
        }
        assertTrue(layout.isScrollBottom())
        var back = 0
        while (true) {
            val c = layout.scrollContentBy(-step)
            val now = contentOffset(layout)
            assertEquals("向上：偏移变化 == 消费量", offset + c, now)
            offset = now; back += c
            if (c > -step) break
        }
        assertTrue(layout.isScrollTop())
        assertEquals(total, -back)
        return total
    }

    private var downTime = 0L
    private var eventTime = 0L

    private fun event(layout: View, action: Int, x: Float, y: Float, dt: Long = 1000) {
        eventTime += dt
        if (action == MotionEvent.ACTION_DOWN) downTime = eventTime
        val e = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        layout.dispatchTouchEvent(e)
        e.recycle()
    }

    // ---------------- 测试 ----------------

    @Test
    fun containerPadding_pinsBelowPadding_andRangeIsExact() {
        val rv = recycler(100, 100)
        val layout = ConsecutiveLayout(activity).apply {
            setPadding(0, 60, 0, 40)
            addView(block(300))
            addView(rv, lp())
            addView(block(500))
        }
        attach(layout)
        assertEquals("可滚动子控件高度 = 一屏 - 上下 padding", h - 60 - 40, rv.height)
        val total = roundTrip(layout, 41)
        assertEquals(300 + 10_000 + 500 + 60 + 40 - h, total)
        // 滚进 rv 内部时，rv 顶部钉在 paddingTop 处
        layout.scrollContentBy(300 + 500)
        assertEquals(layout.scrollY + 60, rv.top)
        assertEquals(500, rvOffset(rv))
    }

    @Test
    fun childMargins_areRespected_andRangeIsExact() {
        val rv = recycler(50, 100)
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300), lp(300, top = 20, bottom = 30))
            addView(rv, lp(top = 40, bottom = 50))
            addView(block(500), lp(500, top = 10))
        }
        attach(layout)
        assertEquals(h - 40 - 50, rv.height)
        val total = roundTrip(layout, 37)
        assertEquals(20 + 300 + 30 + 40 + 5000 + 50 + 10 + 500 - h, total)
    }

    @Test
    fun goneChild_isSkipped_andToggleVisibilityKeepsVisibleContentStill() {
        val hidden = block(800).apply { visibility = View.GONE }
        val rv = recycler(60, 100)
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(200))
            addView(hidden)
            addView(rv, lp())
            addView(block(400))
        }
        attach(layout)
        assertEquals(200 + 6000 + 400 - h, roundTrip(layout, 53))

        layout.scrollContentBy(200 + 1234)        // rv 钉住并内部滚了 1234
        assertEquals(1234, rvOffset(rv))
        hidden.visibility = View.VISIBLE          // 上方出现一个 800 高的 View
        layoutPass(layout)
        assertEquals("rv 仍然钉住", layout.scrollY, rv.top)
        assertEquals("rv 内部位置不变", 1234, rvOffset(rv))
    }

    @Test
    fun dataChangeInsidePinnedList_doesNotMoveContainer() {
        val rv = recycler(100, 100)
        val adapter = rv.adapter as FixedAdapter
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rv, lp())
            addView(block(500))
        }
        attach(layout)
        layout.scrollContentBy(300 + 2000)
        val sy = layout.scrollY
        // 列表在顶部插入 10 项、末尾删除 20 项
        repeat(10) { adapter.heights.add(0, 100) }
        adapter.notifyItemRangeInserted(0, 10)
        repeat(20) { adapter.heights.removeAt(adapter.heights.size - 1) }
        adapter.notifyItemRangeRemoved(adapter.heights.size, 20)
        layoutPass(layout)
        assertEquals("容器位置不受列表内部数据变化影响", sy, layout.scrollY)
        assertEquals("列表仍然钉住", layout.scrollY, rv.top)
        roundTripFromCurrent(layout)
    }

    /** 从当前位置滚到底再滚回顶，每一步精确 */
    private fun roundTripFromCurrent(layout: ConsecutiveLayout) {
        var offset = contentOffset(layout)
        while (true) {
            val c = layout.scrollContentBy(97)
            val now = contentOffset(layout)
            assertEquals(offset + c, now)
            offset = now
            if (c < 97) break
        }
        while (true) {
            val c = layout.scrollContentBy(-97)
            val now = contentOffset(layout)
            assertEquals(offset + c, now)
            offset = now
            if (c > -97) break
        }
        assertEquals(0, offset)
    }

    @Test
    fun listShrinksBelowViewportWhileScrolledIntoIt_layoutClampsWithoutCrash() {
        val rv = recycler(100, 100)
        val adapter = rv.adapter as FixedAdapter
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rv, lp())
            addView(block(500))
        }
        attach(layout)
        layout.scrollContentBy(300 + 5000)
        adapter.heights = MutableList(3) { 100 }   // 只剩 300 高，比一屏矮
        adapter.notifyDataSetChanged()
        layoutPass(layout)
        assertEquals("列表变成内容高度", 300, rv.height)
        assertFalse(rv.canScrollVertically(1))
        assertTrue("容器位置被限制在合法范围", layout.scrollY in 0..(300 + 300 + 500 - h))
        assertEquals(300 + 300 + 500 - h, roundTripTotalFromTop(layout))
    }

    private fun roundTripTotalFromTop(layout: ConsecutiveLayout): Int {
        while (layout.scrollContentBy(-1000) != 0) Unit
        assertTrue(layout.isScrollTop())
        return roundTrip(layout, 61)
    }

    @Test
    fun contentShorterThanViewport_cannotScroll() {
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(200))
            addView(recycler(3, 100), lp())
            addView(block(200))
        }
        attach(layout)
        assertFalse(layout.canScrollVertically(1))
        assertFalse(layout.canScrollVertically(-1))
        assertEquals(0, layout.scrollContentBy(500))
        assertEquals(0, layout.scrollContentBy(-500))
        // 拖动也不动
        event(layout, MotionEvent.ACTION_DOWN, 500f, 900f)
        repeat(30) { event(layout, MotionEvent.ACTION_MOVE, 500f, 900f - (it + 1) * 20) }
        event(layout, MotionEvent.ACTION_UP, 500f, 300f)
        assertEquals(0, layout.scrollY)
    }

    @Test
    fun emptyListAndListWithoutLayoutManager_areTreatedAsPlainChildren() {
        val empty = recycler(0, 100)
        val noLm = RecyclerView(activity)
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(600))
            addView(empty, lp())
            addView(noLm, lp())
            addView(block(900))
        }
        attach(layout)
        assertEquals(600 + 900 - h, roundTrip(layout, 77))
    }

    @Test
    fun secondFingerTakesOver_noJump() {
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(3000))
            addView(block(3000))
        }
        attach(layout)
        event(layout, MotionEvent.ACTION_DOWN, 500f, 900f)
        repeat(20) { event(layout, MotionEvent.ACTION_MOVE, 500f, 900f - (it + 1) * 10) }   // 拖了 200
        val before = layout.scrollY
        assertEquals(200 - slop, before)

        // 第二根手指在 y=300 按下，成为活动手指；第一根手指抬起
        eventTime += 1000
        val pd = MotionEvent.obtain(
            downTime, eventTime, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2,
            arrayOf(props(0), props(1)), arrayOf(coords(500f, 700f), coords(300f, 300f)),
            0, 0, 1f, 1f, 0, 0, 0, 0
        )
        layout.dispatchTouchEvent(pd); pd.recycle()
        assertEquals("第二根手指按下不应该让内容跳动", before, layout.scrollY)
        // 第二根手指向上移动 100
        eventTime += 1000
        val mv = MotionEvent.obtain(
            downTime, eventTime, MotionEvent.ACTION_MOVE, 2,
            arrayOf(props(0), props(1)), arrayOf(coords(500f, 700f), coords(300f, 200f)),
            0, 0, 1f, 1f, 0, 0, 0, 0
        )
        layout.dispatchTouchEvent(mv); mv.recycle()
        assertEquals("跟随第二根手指", before + 100, layout.scrollY)
    }

    private fun props(id: Int) = MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER }
    private fun coords(x: Float, y: Float) = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }

    @Test
    fun tapOnClickableChild_clicks_butTapDuringFling_onlyStops() {
        var clicks = 0
        val button = block(400, clickable = true).apply { setOnClickListener { clicks++ } }
        val layout = ConsecutiveLayout(activity).apply {
            addView(button)
            addView(block(5000))
        }
        attach(layout)
        event(layout, MotionEvent.ACTION_DOWN, 500f, 200f)
        event(layout, MotionEvent.ACTION_UP, 500f, 200f, dt = 50)
        idle()
        assertEquals("普通点击生效", 1, clicks)

        layout.scrollContentBy(0)
        layout.fling(-1)   // 低于最小速度，不会惯性
        layout.scrollContentBy(10)
        layout.scrollTo(0, 0)
        layout.fling(5000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); layout.computeScroll()
        assertEquals(ConsecutiveLayout.SCROLL_STATE_SETTLING, layout.scrollState)
        val y = (button.bottom - layout.scrollY - 10).coerceAtLeast(1).toFloat()
        event(layout, MotionEvent.ACTION_DOWN, 500f, y)
        val stoppedAt = layout.scrollY
        event(layout, MotionEvent.ACTION_UP, 500f, y, dt = 50)
        idle()
        repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); layout.computeScroll() }
        assertEquals("惯性中按下：立即停下", stoppedAt, layout.scrollY)
        assertEquals("惯性中按下：不触发点击", 1, clicks)
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
    }

    @Test
    fun saveAndRestoreState_restoresContainerPosition() {
        fun build() = ConsecutiveLayout(activity).apply {
            id = 4242
            addView(block(2000))
            addView(block(2000))
        }
        val a = build()
        attach(a)
        a.scrollContentBy(1234)
        val state = SparseArray<Parcelable>()
        a.saveHierarchyState(state)

        val b = build()
        attach(b)
        b.restoreHierarchyState(state)
        layoutPass(b)
        assertEquals(1234, b.scrollY)
    }

    /** 模拟 AppBarLayout：向上滚动时先由它消费（折叠）最多 collapse 的距离 */
    private class CollapsingParent(context: android.content.Context, val collapse: Int) :
        FrameLayout(context), NestedScrollingParent3 {
        var collapsed = 0
        private val helper = NestedScrollingParentHelper(this)
        override fun onStartNestedScroll(child: View, target: View, axes: Int, type: Int) =
            (axes and ViewCompat.SCROLL_AXIS_VERTICAL) != 0

        override fun onNestedScrollAccepted(child: View, target: View, axes: Int, type: Int) =
            helper.onNestedScrollAccepted(child, target, axes, type)

        override fun onStopNestedScroll(target: View, type: Int) = helper.onStopNestedScroll(target, type)
        override fun onNestedScroll(t: View, a: Int, b: Int, c: Int, d: Int, type: Int, consumed: IntArray) {}
        override fun onNestedScroll(t: View, a: Int, b: Int, c: Int, d: Int, type: Int) {}
        override fun onNestedPreScroll(target: View, dx: Int, dy: Int, consumed: IntArray, type: Int) {
            if (dy > 0 && collapsed < collapse) {
                val c = minOf(dy, collapse - collapsed)
                collapsed += c
                consumed[1] += c
            }
        }
    }

    @Test
    fun outerNestedParent_consumesFirst_thenContainer_contentStillFollowsFinger() {
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(3000))
        }
        val parent = CollapsingParent(activity, 150).apply {
            addView(layout, FrameLayout.LayoutParams(w, h))
        }
        attach(layout, parent)
        event(layout, MotionEvent.ACTION_DOWN, 500f, 900f)
        repeat(50) { event(layout, MotionEvent.ACTION_MOVE, 500f, 900f - (it + 1) * 10) }   // 手指上移 500
        event(layout, MotionEvent.ACTION_UP, 500f, 400f)
        assertEquals("外层先折叠 150", 150, parent.collapsed)
        assertEquals("剩下的由容器滚动：总和 == 手指位移 - slop", 500 - slop - 150, layout.scrollY)
    }

    @Test
    fun horizontalSwipeOnHorizontalList_doesNotScrollContainer() {
        val listH = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
            itemAnimator = null
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 50
                override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(View(p.context)) {}
                override fun onBindViewHolder(hd: RecyclerView.ViewHolder, pos: Int) {
                    hd.itemView.layoutParams = RecyclerView.LayoutParams(300, ViewGroup.LayoutParams.MATCH_PARENT)
                }
            }
        }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(200))
            addView(listH, lp(300))
            addView(block(3000))
        }
        attach(layout)
        // 在横向列表上向左划，带一点纵向抖动
        event(layout, MotionEvent.ACTION_DOWN, 900f, 350f)
        repeat(40) { event(layout, MotionEvent.ACTION_MOVE, 900f - (it + 1) * 15, 350f - (it % 3)) }
        event(layout, MotionEvent.ACTION_UP, 300f, 350f)
        assertEquals("容器没有纵向滚动", 0, layout.scrollY)
        assertTrue("横向列表滚动了", listH.computeHorizontalScrollOffset() > 0)

        // 纵向为主的拖动仍然由容器处理
        event(layout, MotionEvent.ACTION_DOWN, 500f, 350f)
        repeat(20) { event(layout, MotionEvent.ACTION_MOVE, 500f + (it % 2), 350f - (it + 1) * 10) }
        event(layout, MotionEvent.ACTION_UP, 500f, 150f)
        assertEquals(200 - slop, layout.scrollY)
    }

    @Test
    fun upwardFling_fromBottom_chainsBackToTop_exactAccounting() {
        val rvA = recycler(40, 100)
        val rvB = recycler(40, 100)
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rvA, lp())
            addView(block(300))
            addView(rvB, lp())
        }
        attach(layout)
        while (layout.scrollContentBy(5000) != 0) Unit
        val start = contentOffset(layout)
        assertEquals(300 + 4000 + 300 + 4000 - h, start)
        // 归位后：rvA 在屏幕上方，已被滚到末尾
        layoutPass(layout)
        assertFalse(rvA.canScrollVertically(1))

        var reported = 0
        layout.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
            override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                reported += dy
            }
        })
        layout.fling(-30000)
        var last = start
        repeat(1500) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            layout.computeScroll()
            val now = contentOffset(layout)
            assertTrue("向上惯性单调后退：$last -> $now", now <= last)
            last = now
        }
        idle()
        assertEquals("回调累计 == 实际偏移变化", last - start, reported)
        assertTrue("回到了很靠上的位置", last < start - 3000)
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
    }

    @Test
    fun smoothScrollBy_travelsExactlyRequestedDistance() {
        val rv = recycler(100, 100)
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rv, lp())
            addView(block(500))
        }
        attach(layout)
        layout.smoothScrollBy(3000, 300)
        repeat(60) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            layout.computeScroll()
        }
        assertEquals("平滑滚动正好 3000（跨越了头部和列表的边界）", 3000, contentOffset(layout))
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
    }

    @Test
    fun tapOnListItemDuringContainerFling_stopsWithoutClicking() {
        var clicks = 0
        val rv = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            itemAnimator = null
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 3
                override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(View(p.context).apply {
                    isClickable = true
                    setOnClickListener { clicks++ }
                }) {}
                override fun onBindViewHolder(hd: RecyclerView.ViewHolder, pos: Int) {
                    hd.itemView.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200)
                }
            }
        }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rv, lp())             // 600 高，比一屏矮：不会接管惯性，惯性由容器自己完成
            addView(block(8000))
        }
        attach(layout)
        // 先确认：静止时点列表项能点击
        event(layout, MotionEvent.ACTION_DOWN, 500f, 400f)
        event(layout, MotionEvent.ACTION_UP, 500f, 400f, dt = 50)
        idle()
        assertEquals(1, clicks)

        layout.fling(2500)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); layout.computeScroll()
        assertEquals(ConsecutiveLayout.SCROLL_STATE_SETTLING, layout.scrollState)
        val y = (rv.top - layout.scrollY + 100).toFloat()
        assertTrue("列表项还在屏幕上", y > 0)
        event(layout, MotionEvent.ACTION_DOWN, 500f, y)
        event(layout, MotionEvent.ACTION_UP, 500f, y, dt = 50)
        idle()
        assertEquals("惯性中按在列表项上：只停下，不点击", 1, clicks)
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
    }

    @Test
    fun listOverscrollAtContainerEnd_isShownAtContainerEdge_notInsideTheList() {
        var listEdgePulled = false
        val rv = recycler(100, 100).apply {
            edgeEffectFactory = object : RecyclerView.EdgeEffectFactory() {
                override fun createEdgeEffect(view: RecyclerView, direction: Int) = object : android.widget.EdgeEffect(view.context) {
                    override fun onPull(deltaDistance: Float) { listEdgePulled = true; super.onPull(deltaDistance) }
                    override fun onPull(deltaDistance: Float, displacement: Float) { listEdgePulled = true; super.onPull(deltaDistance, displacement) }
                    override fun onPullDistance(deltaDistance: Float, displacement: Float): Float {
                        if (deltaDistance > 0f) listEdgePulled = true
                        return super.onPullDistance(deltaDistance, displacement)
                    }
                }
            }
        }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rv, lp())
        }
        attach(layout)
        // 整体在顶部，按在列表上（列表在屏幕中间）往下拉
        event(layout, MotionEvent.ACTION_DOWN, 500f, 500f)
        repeat(30) { event(layout, MotionEvent.ACTION_MOVE, 500f, 500f + (it + 1) * 10) }
        assertFalse("越界效果不应出现在列表自己的边缘（屏幕中间）", listEdgePulled)
        assertEquals(0, layout.scrollY)
        assertEquals(0, rvOffset(rv))
        event(layout, MotionEvent.ACTION_UP, 500f, 800f)
    }

    @Test
    fun nestedConsecutiveLayout_roundTripAndDragAreExact() {
        val rvI = recycler(40, 100)
        val inner = ConsecutiveLayout(activity).apply {
            addView(block(400))
            addView(rvI, lp())
            addView(block(300))
        }
        val outer = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(inner, lp(ViewGroup.LayoutParams.MATCH_PARENT))
            addView(block(500))
        }
        attach(outer)
        assertEquals(h, inner.height)
        fun total() = outer.scrollY + inner.scrollY + rvOffset(rvI)

        // 整体来回滚动，每一步精确
        var offset = 0
        var down = 0
        while (true) {
            val c = outer.scrollContentBy(73)
            assertEquals(offset + c, total())
            offset = total(); down += c
            if (c < 73) break
        }
        assertEquals("300 + (400 + 4000 + 300) + 500 - 一屏", 300 + 400 + 4000 + 300 + 500 - h, down)
        while (true) {
            val c = outer.scrollContentBy(-73)
            assertEquals(offset + c, total())
            offset = total()
            if (c > -73) break
        }
        assertEquals(0, total())

        // 在内层的普通区域按下拖动：内层处理，与外层通过嵌套滑动接力，内容与手指同步
        val startY = 500f
        event(outer, MotionEvent.ACTION_DOWN, 500f, startY)
        repeat(60) {
            val y = startY - (it + 1) * 7
            event(outer, MotionEvent.ACTION_MOVE, 500f, y)
            val finger = (startY - y).toInt()
            assertEquals("第 ${it + 1} 步", if (finger > slop) finger - slop else 0, total())
        }
        event(outer, MotionEvent.ACTION_UP, 500f, startY - 420)
    }

    @Test
    fun focusRequestInPlainChild_scrollsItIntoView() {
        val target = View(activity)
        val tall = FrameLayout(activity).apply {
            addView(target, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50).apply { topMargin = 2500 })
        }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(tall, lp(3000))
        }
        attach(layout)
        target.requestRectangleOnScreen(android.graphics.Rect(0, 0, 100, 50), true)
        val bottomOnScreen = tall.top + 2550 - layout.scrollY
        assertTrue("目标显示在屏幕内：$bottomOnScreen", bottomOnScreen in 50..h)
    }

    @Test
    fun accessibilityScrollForward_scrollsOnePage() {
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(recycler(100, 100), lp())
        }
        attach(layout)
        val info = android.view.accessibility.AccessibilityNodeInfo.obtain()
        layout.onInitializeAccessibilityNodeInfo(info)
        assertTrue(info.isScrollable)
        assertTrue(layout.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        repeat(40) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); layout.computeScroll() }
        assertEquals("向下翻一页", h, contentOffset(layout))
    }

    @Test
    fun scrollChildId_wrappedList_isCoordinated_andTouchIsSplitByArea() {
        val rv = recycler(60, 100).apply { id = View.generateViewId() }
        var rvDragged = false
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) rvDragged = true
            }
        })
        // 包裹布局：150 高的标题 + 列表（占满剩余空间）
        val wrapper = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(View(activity), android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150))
            addView(rv, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(wrapper, lp(ViewGroup.LayoutParams.MATCH_PARENT).apply { scrollChildId = rv.id })
            addView(block(500))
        }
        attach(layout)
        assertEquals("包裹布局最高一屏", h, wrapper.height)
        assertEquals("列表占包裹布局剩余空间", h - 150, rv.height)
        fun total() = layout.scrollY + rvOffset(rv)

        // 1. 整体来回滚动精确：包裹布局钉住时，滚动的是它里面的列表
        var offset = 0
        var down = 0
        while (true) {
            val c = layout.scrollContentBy(71)
            assertEquals(offset + c, total())
            offset = total(); down += c
            if (c < 71) break
        }
        assertEquals("300 + 1000 + 500 - 一屏 + 列表内部（6000 - 850）", 300 + 1000 + 500 - h + (6000 - (h - 150)), down)
        while (true) {
            val c = layout.scrollContentBy(-71)
            assertEquals(offset + c, total())
            offset = total()
            if (c > -71) break
        }
        assertEquals(0, total())

        // 2. 包裹布局钉住后，按在它的标题上拖：容器接管，驱动里面的列表
        layout.scrollContentBy(300)
        assertEquals(300, layout.scrollY)
        val base = total()
        var y = 140f                                                // 标题区域（屏幕 0..150）
        event(layout, MotionEvent.ACTION_DOWN, 500f, y)
        repeat(12) {
            y -= 10f
            event(layout, MotionEvent.ACTION_MOVE, 500f, y)
        }
        event(layout, MotionEvent.ACTION_UP, 500f, y)
        assertFalse("按在标题上：列表没有自己处理拖动", rvDragged)
        assertEquals("容器接管并精确驱动列表", base + (120 - slop), total())

        // 3. 按在列表区域拖：列表自己处理（原生），同样精确
        val base2 = total()
        y = 800f
        event(layout, MotionEvent.ACTION_DOWN, 500f, y)
        repeat(30) {
            y -= 10f
            event(layout, MotionEvent.ACTION_MOVE, 500f, y)
        }
        event(layout, MotionEvent.ACTION_UP, 500f, y)
        assertTrue("按在列表上：列表自己处理拖动", rvDragged)
        assertEquals(base2 + (300 - slop), total())
    }

    @Test
    fun scrollChildId_pointingToMissingView_isTreatedAsPlainChild() {
        val wrapper = FrameLayout(activity).apply { addView(View(activity), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 2000)) }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(wrapper, lp().apply { scrollChildId = 123456 })
        }
        attach(layout)
        assertEquals("找不到指定控件：按普通控件处理（不限高）", 2000, wrapper.height)
        assertEquals(300 + 2000 - h, roundTrip(layout, 97))
    }

    @Test
    fun hiddenDuringFling_stopsImmediately_andDoesNotJumpWhenShownAgain() {
        // 模拟 Fragment 的根布局是 ConsecutiveLayout，用 hide / show 切换（父布局变为 GONE 再变回 VISIBLE）
        val fragmentContainer = FrameLayout(activity)
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(recycler(200, 100), lp())
            addView(block(500))
        }
        fragmentContainer.addView(layout, FrameLayout.LayoutParams(w, h))
        activity.setContentView(fragmentContainer, FrameLayout.LayoutParams(w, h))
        layoutPass(layout)
        var lastState = -1
        layout.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
            override fun onScrollStateChanged(layout: ConsecutiveLayout, state: Int) {
                lastState = state
            }
        })

        layout.fling(8000)
        repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); layout.computeScroll() }
        assertEquals(ConsecutiveLayout.SCROLL_STATE_SETTLING, layout.scrollState)

        fragmentContainer.visibility = View.GONE                    // hide
        assertEquals("隐藏后立即停止惯性", ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
        assertEquals("监听收到空闲", ConsecutiveLayout.SCROLL_STATE_IDLE, lastState)
        val stoppedAt = contentOffset(layout)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))   // 隐藏了一段时间
        fragmentContainer.visibility = View.VISIBLE                 // show
        layoutPass(layout)
        repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); layout.computeScroll() }
        assertEquals("重新显示后停在离开时的位置，不会跳到惯性终点", stoppedAt, contentOffset(layout))
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
    }

    /**
     * 复现“疯狂往下滑再滑回去”：在各个位置随机拖动、随机方向惯性，
     * 每一步之后，滚动监听累计的 dy 必须严格等于整体内容的真实偏移；最后回到顶部时累计值必须是 0
     */
    @Test
    fun crazyScrolling_reportedTotalAlwaysEqualsRealOffset() {
        val rvA = recycler(60, 100)
        val nsv = NestedScrollView(activity).apply {
            addView(View(activity).apply { minimumHeight = 2500 },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val innerRv = recycler(50, 100)
        val inner = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(innerRv, lp())
            addView(block(200))
        }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rvA, lp())
            addView(block(200))
            addView(nsv, lp())
            addView(inner, lp(ViewGroup.LayoutParams.MATCH_PARENT))
            addView(block(400))
        }
        attach(layout)
        fun total() = layout.scrollY + rvOffset(rvA) + nsv.scrollY + inner.scrollY + rvOffset(innerRv)
        var reported = 0
        layout.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
            override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                reported += dy
            }
        })
        fun pump(frames: Int) = repeat(frames) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            layout.computeScroll()
        }

        val rnd = java.util.Random(2026)
        repeat(300) { step ->
            val x = 300f + rnd.nextInt(500)
            val startY = 60f + rnd.nextInt(880)
            val up = rnd.nextInt(10) < 6                      // 偏向往下滚，制造“往下滑再滑回去”
            val fling = rnd.nextInt(3) == 0
            val moves = 3 + rnd.nextInt(15)
            val stepPx = (if (fling) 60 else 8 + rnd.nextInt(25)) * (if (up) -1 else 1)
            val dt = if (fling) 10L else 1000L
            var y = startY
            event(layout, MotionEvent.ACTION_DOWN, x, y, dt)
            repeat(moves) {
                y = (y + stepPx).coerceIn(5f, 995f)
                event(layout, MotionEvent.ACTION_MOVE, x, y, dt)
            }
            event(layout, MotionEvent.ACTION_UP, x, y, dt)
            pump(if (fling) 200 else 2)
            idle()
            assertEquals("第 $step 次操作后：累计的 dy == 真实偏移", total(), reported)
        }
        // 最后回到顶部
        while (layout.scrollContentBy(-1000) != 0) Unit
        assertEquals(0, total())
        assertEquals("回到顶部后累计值是 0", 0, reported)
    }

    @Test
    fun rapidDirectionReversals_stayExact() {
        val rv = recycler(80, 100)
        val nsv = NestedScrollView(activity).apply {
            addView(View(activity).apply { minimumHeight = 2500 },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val layout = ConsecutiveLayout(activity).apply {
            addView(block(300))
            addView(rv, lp())
            addView(block(200))
            addView(nsv, lp())
            addView(block(300))
        }
        attach(layout)
        val rnd = java.util.Random(7)
        var offset = 0
        repeat(3000) {
            val dy = rnd.nextInt(1201) - 500          // 偏向向下的随机来回
            val c = layout.scrollContentBy(dy)
            val now = contentOffset(layout)
            assertEquals("第 $it 次（dy=$dy）", offset + c, now)
            assertTrue(abs(c) <= abs(dy))
            offset = now
        }
    }
}
