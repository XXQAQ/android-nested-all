package com.xq.nestedrv.consecutive

import com.xq.nested.consecutive.ConsecutiveLayout
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.xq.nestedrv.R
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

/** 用真实的演示页（挂了所有类型的滑动控件）冒烟：属性解析、布局、整页来回滚动、逐个跳转、整页惯性 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ConsecutiveActivityTest {

    private val w = 1080
    private val h = 1800
    private lateinit var activity: ConsecutiveActivity
    private lateinit var layout: ConsecutiveLayout

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(ConsecutiveActivity::class.java).setup().get()
        layout = activity.findViewById(R.id.consecutive)
        layoutPass()
    }

    private fun layoutPass() {
        shadowOf(Looper.getMainLooper()).idle()
        layout.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        layout.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun children() = (0 until layout.childCount).map { layout.getChildAt(it) }

    @Test
    fun allSections_inflate_andScrollablesAreCappedToOneScreen() {
        val stickies = children().filter { (it.layoutParams as ConsecutiveLayout.LayoutParams).isSticky }
        assertEquals("4 个吸顶标题被解析", 4, stickies.size)
        val tags = children().mapNotNull { it.tag as? String }
        for (t in listOf("线性列表", "横向列表", "NestedScrollView", "网格", "瀑布流", "短列表",
            "嵌套容器", "倒序列表", "包裹的列表", "长列表")) {
            assertTrue("区块 $t 存在", t in tags)
        }
        // 所有纵向滚动控件都不超过一屏
        for (c in children()) {
            val lp = c.layoutParams as ConsecutiveLayout.LayoutParams
            if (lp.isSticky) continue
            assertTrue("${c.tag} 高 ${c.height} 不超过一屏", c.height <= h)
        }
        val short = activity.findViewById<RecyclerView>(R.id.listShort)
        assertFalse("短列表不足一屏，不能滚动", short.canScrollVertically(1))
        val reverse = activity.findViewById<RecyclerView>(R.id.listReverse)
        assertFalse("倒序列表还没滚到，处在视觉顶部", reverse.canScrollVertically(-1))
    }

    @Test
    fun wholePage_scrollsToBottomAndBack_withSameDistance() {
        var down = 0
        var guard = 0
        while (guard++ < 100_000) {
            val c = layout.scrollContentBy(397)
            down += c
            if (c == 0) break
        }
        assertTrue(layout.isScrollBottom())
        assertTrue("整页滚动了相当长的距离：$down", down > 30_000)

        var up = 0
        guard = 0
        while (guard++ < 100_000) {
            val c = layout.scrollContentBy(-397)
            up -= c
            if (c == 0) break
        }
        assertTrue(layout.isScrollTop())
        assertEquals("向下和向上的总距离一致（没有丢失或多出）", down, up)
        assertEquals(0, layout.scrollY)
    }

    @Test
    fun jumpToEverySection_thenScrollBackToTop_isConsistent() {
        for (c in children().filter { it.tag is String }) {
            layout.scrollToChild(c)
            layoutPass()
            val inset = run {
                var s = 0
                for (k in layout.indexOfChild(c) - 1 downTo 0) {
                    val p = layout.getChildAt(k)
                    if ((p.layoutParams as ConsecutiveLayout.LayoutParams).isSticky) { s = p.height; break }
                }
                s
            }
            val expected = (c.top - inset).coerceAtMost(maxScroll())
            assertEquals("跳到 ${c.tag}", expected, layout.scrollY)
        }
        // 从最后一个区块一路滚回顶部，不会卡住
        var guard = 0
        while (layout.scrollContentBy(-1000) != 0 && guard < 100_000) guard++
        assertTrue(layout.isScrollTop())
    }

    private fun maxScroll(): Int {
        val last = layout.getChildAt(layout.childCount - 1)
        return (last.bottom + layout.paddingBottom - layout.height).coerceAtLeast(0)
    }

    @Test
    fun longFlingAcrossTheWholePage_accountingIsExact_andEndsIdle() {
        var reported = 0
        layout.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
            override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                reported += dy
            }
        })
        var last = 0
        repeat(40) {   // 连续多次惯性，一路跨过所有区块直到底部
            layout.fling(30000)
            repeat(400) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                layout.computeScroll()
            }
            if (layout.isScrollBottom()) return@repeat
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("惯性一路到了底部", layout.isScrollBottom())
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, layout.scrollState)
        // 往回同样一路惯性到顶
        repeat(40) {
            layout.fling(-30000)
            repeat(400) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                layout.computeScroll()
            }
            if (layout.isScrollTop()) return@repeat
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("惯性一路回到顶部", layout.isScrollTop())
        assertEquals("来回之后累计滚动量回到 0", 0, reported - last)
    }

    @Test
    fun xmlScrollChildAttribute_isParsed_andWrappedListScrollsWhenPinned() {
        val wrapped = activity.findViewById<RecyclerView>(R.id.listWrapped)
        val wrapper = wrapped.parent as View
        val lp = wrapper.layoutParams as ConsecutiveLayout.LayoutParams
        assertEquals("app:layout_scrollChild 被解析", R.id.listWrapped, lp.scrollChildId)

        layout.scrollToChild(wrapper)
        layoutPass()
        val pinnedAt = layout.scrollY
        assertEquals("包裹布局钉在吸顶标题下方", wrapper.top - stickyAbove(wrapper), pinnedAt)
        assertEquals("跳转时内部列表在开头", 0, wrapped.computeVerticalScrollOffset())
        val c = layout.scrollContentBy(500)
        assertEquals(500, c)
        assertEquals("钉住时滚动的是包裹布局里的列表，容器不动", pinnedAt, layout.scrollY)
        assertTrue("内部列表滚动了", wrapped.computeVerticalScrollOffset() > 0)
    }

    private fun stickyAbove(v: View): Int {
        for (k in layout.indexOfChild(v) - 1 downTo 0) {
            val p = layout.getChildAt(k)
            if ((p.layoutParams as ConsecutiveLayout.LayoutParams).isSticky) return p.height
        }
        return 0
    }
}
