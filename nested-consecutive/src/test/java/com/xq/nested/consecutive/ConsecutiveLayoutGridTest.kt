package com.xq.nested.consecutive

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * 不同 LayoutManager 的 RecyclerView：容器从头滚到尾、再滚回来，
 * 总距离必须严格等于“容器自身范围 + 列表内容高度 - 列表高度”，并且列表必须真的滚到了底 / 顶。
 * （如果“能否继续滚动”的判断有误，容器会提前越过列表，总距离就会对不上）
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ConsecutiveLayoutGridTest {

    private lateinit var activity: Activity
    private val w = 1080
    private val h = 1000

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    private fun adapter(heights: IntArray, widthPx: Int = ViewGroup.LayoutParams.MATCH_PARENT) =
        object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = heights.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(View(p.context)) {}
            override fun onBindViewHolder(hd: RecyclerView.ViewHolder, pos: Int) {
                hd.itemView.layoutParams = RecyclerView.LayoutParams(widthPx, heights[pos])
            }
        }

    private fun run(rv: RecyclerView, listContentHeight: Int, step: Int) {
        val layout = ConsecutiveLayout(activity).apply {
            addView(View(activity), ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 300))
            addView(rv, ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(View(activity), ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 500))
        }
        activity.setContentView(layout, FrameLayout.LayoutParams(w, h))
        shadowOf(Looper.getMainLooper()).idle()
        layout.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("初始状态：还没滚到的列表在视觉顶部", !rv.canScrollVertically(-1))

        var down = 0
        while (true) {
            val c = layout.scrollContentBy(step)
            down += c
            if (c < step) break
        }
        assertTrue("列表滚到了底", !rv.canScrollVertically(1))
        assertEquals("总距离 = 300 + 500 + 列表内容 - 一屏", 300 + 500 + listContentHeight - h, down)

        var up = 0
        while (true) {
            val c = layout.scrollContentBy(-step)
            up -= c
            if (c > -step) break
        }
        assertTrue("列表滚回了顶", !rv.canScrollVertically(-1))
        assertEquals(down, up)
        assertEquals(0, layout.scrollY)
    }

    @Test
    fun linear_variableHeights() {
        val hs = IntArray(120) { 40 + (it * 53) % 170 }
        run(RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity); itemAnimator = null; adapter = adapter(hs)
        }, hs.sum(), 61)
    }

    @Test
    fun grid_threeColumns_rowsOfEqualHeight_withPartialLastRow() {
        val n = 100                                  // 34 行，最后一行只有 1 项
        val hs = IntArray(n) { 120 }
        run(RecyclerView(activity).apply {
            layoutManager = GridLayoutManager(activity, 3); itemAnimator = null; adapter = adapter(hs)
        }, ((n + 2) / 3) * 120, 47)
    }

    @Test
    fun grid_withFullWidthHeaders() {
        // 每 7 项一个占满整行的标题（高 60），其余 3 列（高 150）
        val n = 140
        val isHeader = BooleanArray(n) { it % 7 == 0 }
        val hs = IntArray(n) { if (isHeader[it]) 60 else 150 }
        val glm = GridLayoutManager(activity, 3).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (isHeader[position]) 3 else 1
            }
        }
        // 计算真实内容高度：标题一行；普通项每 3 个一行
        var content = 0
        var i = 0
        while (i < n) {
            if (isHeader[i]) { content += 60; i++; continue }
            var inRow = 0
            while (i < n && !isHeader[i] && inRow < 3) { i++; inRow++ }
            content += 150
        }
        run(RecyclerView(activity).apply { layoutManager = glm; itemAnimator = null; adapter = adapter(hs) }, content, 53)
    }

    @Test
    fun staggeredGrid_twoColumns() {
        // 两列交替放置、两列高度相同，便于得到精确的内容高度
        val n = 80
        val hs = IntArray(n) { if ((it / 2) % 2 == 0) 100 else 180 }
        // 注意：GAP_HANDLING_NONE + wrap_content 时 StaggeredGridLayoutManager 自身会测出 0 高（与容器无关），这里用默认策略
        val sglm = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
        val content = (0 until n step 2).sumOf { hs[it] }
        run(RecyclerView(activity).apply { layoutManager = sglm; itemAnimator = null; adapter = adapter(hs) }, content, 59)
    }

    @Test
    fun linear_reverseLayout() {
        val hs = IntArray(60) { 90 }
        run(RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity, LinearLayoutManager.VERTICAL, true); itemAnimator = null; adapter = adapter(hs)
        }, hs.sum(), 43)
    }
}
