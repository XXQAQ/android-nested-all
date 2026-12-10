package com.xq.nestedrv.consecutive

import com.xq.nested.consecutive.ConsecutiveLayout
import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xq.nested.layoutmanager.NestedViewportLayoutManager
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
import java.time.Duration

/** ConsecutiveLayout 与我们自己写的 NestedViewportLayoutManager 组合使用 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ConsecutiveWithViewportLmTest {

    private lateinit var activity: Activity
    private val w = 1080
    private val h = 1000

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    private fun leafAdapter(n: Int) = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = n
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(View(p.context)) {}
        override fun onBindViewHolder(hd: RecyclerView.ViewHolder, pos: Int) {
            hd.itemView.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 40 + (pos * 37) % 90)
        }
    }

    private val innerLists = ArrayList<RecyclerView>()
    private val sharedPool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 60) }

    /** 分组列表：每个分组 = 标题 + 内层 RecyclerView（NestedViewportLayoutManager） */
    private fun groupedList(groupSizes: IntArray) = RecyclerView(activity).apply {
        layoutManager = LinearLayoutManager(activity)
        itemAnimator = null
        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = groupSizes.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                val inner = RecyclerView(p.context).apply {
                    itemAnimator = null
                    layoutManager = NestedViewportLayoutManager()
                    setRecycledViewPool(sharedPool)
                }
                innerLists.add(inner)
                val box = LinearLayout(p.context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    addView(View(p.context), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 60))
                    addView(inner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                return object : RecyclerView.ViewHolder(box) {}
            }

            override fun onBindViewHolder(hd: RecyclerView.ViewHolder, pos: Int) {
                ((hd.itemView as LinearLayout).getChildAt(1) as RecyclerView).adapter = leafAdapter(groupSizes[pos])
            }
        }
    }

    private fun attach(layout: ConsecutiveLayout) {
        activity.setContentView(layout, FrameLayout.LayoutParams(w, h))
        pass(layout)
    }

    private fun pass(layout: ConsecutiveLayout) {
        shadowOf(Looper.getMainLooper()).idle()
        layout.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** 模拟一帧：触发 PreDraw（NestedViewportLayoutManager 在这里按可视区增量更新） */
    private fun frame(layout: ConsecutiveLayout) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        layout.viewTreeObserver.dispatchOnPreDraw()
    }

    @Test
    fun B_groupedListWithViewportLm_insideConsecutiveLayout_keepsRecycling() {
        val outer = groupedList(intArrayOf(3, 1000, 20, 1000, 5))
        val layout = ConsecutiveLayout(activity).apply {
            addView(View(activity), ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 400))
            addView(outer, ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(View(activity), ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 600))
        }
        attach(layout)
        assertEquals("分组列表作为连贯滚动子控件，高度最多一屏", h, outer.height)

        var down = 0
        var maxInnerChildren = 0
        while (true) {
            val c = layout.scrollContentBy(137)
            down += c
            frame(layout)
            for (rv in innerLists) if (rv.isAttachedToWindow) maxInnerChildren = maxOf(maxInnerChildren, rv.childCount)
            if (c == 0) break
        }
        assertTrue(layout.isScrollBottom())
        assertTrue("滚过了两个 1000 项的分组：$down", down > 50_000)
        assertTrue("内层列表始终只布局屏幕附近的 item（复用有效），最多 $maxInnerChildren 个", maxInnerChildren in 1..80)

        var up = 0
        while (true) {
            val c = layout.scrollContentBy(-137)
            up -= c
            frame(layout)
            for (rv in innerLists) if (rv.isAttachedToWindow) maxInnerChildren = maxOf(maxInnerChildren, rv.childCount)
            if (c == 0) break
        }
        assertTrue(layout.isScrollTop())
        assertEquals("往返距离一致", down, up)
        assertTrue("往回滚时也只布局屏幕附近的 item：$maxInnerChildren", maxInnerChildren <= 80)
    }

    @Test
    fun A_viewportLmDirectlyInConsecutiveLayout_layoutsEverything() {
        val rv = RecyclerView(activity).apply {
            itemAnimator = null
            layoutManager = NestedViewportLayoutManager()
            adapter = leafAdapter(1000)
        }
        val layout = ConsecutiveLayout(activity).apply {
            addView(View(activity), ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 400))
            addView(rv, ConsecutiveLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        attach(layout)
        frame(layout)
        // 记录现状：它找不到外层 RecyclerView，会把可视区当成整个列表
        println("DBG directChild rv.height=${rv.height} children=${rv.childCount}")
    }
}
