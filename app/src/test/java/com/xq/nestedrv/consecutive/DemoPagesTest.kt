package com.xq.nestedrv.consecutive

import com.xq.nested.consecutive.ConsecutiveLayout
import android.os.Looper
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xq.nestedrv.DemoHubActivity
import com.xq.nestedrv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

/** 总测试页面、单项场景页、多 Fragment 切换页 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class DemoPagesTest {

    private val w = 1080
    private val h = 1800

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun layoutPass(l: ConsecutiveLayout) {
        idle()
        l.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        l.layout(0, 0, w, h)
        idle()
    }

    private fun pump(l: ConsecutiveLayout, frames: Int) = repeat(frames) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        l.computeScroll()
    }

    // ---------------- 总测试页面 ----------------

    @Test
    fun hub_everyEntryOpensItsPage() {
        val hub = Robolectric.buildActivity(DemoHubActivity::class.java).setup().get()
        val entries = hub.sections.flatMap { it.second }
        assertEquals("1 个嵌套 RV + 2 个综合 + 每个单项场景一个 + 1 个 Compose", 4 + ConsecutiveScenarioActivity.Scenario.entries.size, entries.size)
        val root = hub.window.decorView
        for (e in entries) {
            val item = root.findViewWithTag<View>(e.title)
            assertNotNull("入口 ${e.title} 显示出来了", item)
            item.performClick()
            val started = shadowOf(hub).nextStartedActivity
            assertNotNull("点击 ${e.title} 打开了页面", started)
            assertEquals(e.intent().component, started.component)
            // 页面在清单里注册过，能真正启动
            assertNotNull(hub.packageManager.resolveActivity(started, 0))
        }
    }

    @Test
    fun composeDemo_startsAndComposes() {
        val a = Robolectric.buildActivity(com.xq.nestedrv.compose.ComposeConsecutiveActivity::class.java).setup().get()
        idle()
        val content = a.window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content)
        val composeView = content.getChildAt(0)
        assertTrue("内容是 ComposeView：$composeView", composeView is androidx.compose.ui.platform.ComposeView)
    }

    // ---------------- 单项场景页 ----------------

    @Test
    fun everyScenario_scrollsToBottomAndBack_exactly() {
        for (s in ConsecutiveScenarioActivity.Scenario.entries) {
            val a = Robolectric.buildActivity(
                ConsecutiveScenarioActivity::class.java,
                ConsecutiveScenarioActivity.intent(androidx.test.core.app.ApplicationProvider.getApplicationContext(), s)
            ).setup().get()
            val l = a.layout
            layoutPass(l)
            for (i in 0 until l.childCount) {
                val c = l.getChildAt(i)
                assertTrue("${s.title}：第 $i 个子控件高 ${c.height} 不超过一屏", c.height <= h)
            }
            var reported = 0
            l.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
                override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                    reported += dy
                }
            })
            var down = 0
            var guard = 0
            while (guard++ < 100_000) {
                val c = l.scrollContentBy(397)
                down += c
                if (c == 0) break
            }
            assertTrue("${s.title}：到底", l.isScrollBottom())
            assertTrue("${s.title}：滚动了一段距离 $down", down > h)
            var up = 0
            guard = 0
            while (guard++ < 100_000) {
                val c = l.scrollContentBy(-397)
                up -= c
                if (c == 0) break
            }
            assertTrue("${s.title}：回到顶部", l.isScrollTop())
            assertEquals("${s.title}：向下和向上的距离一致", down, up)
            assertEquals("${s.title}：累计滚动回到 0", 0, reported)

            // 整页惯性到底再惯性回顶，累计值仍然回到 0
            repeat(30) { if (!l.isScrollBottom()) { l.fling(30000); pump(l, 300) } }
            assertTrue("${s.title}：惯性到底", l.isScrollBottom())
            repeat(30) { if (!l.isScrollTop()) { l.fling(-30000); pump(l, 300) } }
            idle()
            assertTrue("${s.title}：惯性回到顶部", l.isScrollTop())
            assertEquals("${s.title}：惯性来回后累计滚动回到 0", 0, reported)
            assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, l.scrollState)
        }
    }

    // ---------------- 多 Fragment 切换 ----------------

    private fun firstListOf(l: ConsecutiveLayout): RecyclerView =
        (0 until l.childCount).map { l.getChildAt(it) }.first { it is RecyclerView } as RecyclerView

    /** 列表的精确位置：第一个可见项的位置和它的 top */
    private fun listPosition(rv: RecyclerView): Pair<Int, Int> {
        val first = rv.getChildAt(0)
        return rv.getChildAdapterPosition(first) to first.top
    }

    @Test
    fun fragments_eachTabKeepsItsOwnPosition_acrossShowHide() {
        val a = Robolectric.buildActivity(ConsecutiveFragmentsActivity::class.java).setup().get()
        val home = a.fragmentAt(0)!!
        val l0 = home.layout!!
        layoutPass(l0)
        assertEquals(0, a.current)
        assertEquals("只创建了当前 Tab", null, a.fragmentAt(1))

        assertEquals(3000, l0.scrollContentBy(3000))
        val l0Scroll = l0.scrollY
        val l0List = listPosition(firstListOf(l0))

        a.selectTab(1)
        val l1 = a.fragmentAt(1)!!.layout!!
        layoutPass(l1)
        assertTrue("首页被隐藏", home.isHidden)
        assertEquals("首页的根布局 GONE", View.GONE, l0.visibility)
        assertTrue("新 Tab 从顶部开始", l1.isScrollTop())
        assertEquals(1234, l1.scrollContentBy(1234))

        a.selectTab(0)
        layoutPass(l0)
        assertEquals("首页的容器位置保留", l0Scroll, l0.scrollY)
        assertEquals("首页的列表位置保留", l0List, listPosition(firstListOf(l0)))
        assertEquals("首页的累计滚动", 3000L, home.totalScrolled)
        assertEquals("发现页的累计滚动", 1234L, a.fragmentAt(1)!!.totalScrolled)

        // 再次点击当前 Tab：回到顶部
        a.selectTab(0)
        layoutPass(l0)
        assertTrue("再次点击回到顶部", l0.isScrollTop())
        assertFalse("首页的列表也回到开头", firstListOf(l0).canScrollVertically(-1))
    }

    @Test
    fun fragments_switchAwayDuringFling_stopsAndDoesNotJumpWhenBack() {
        val a = Robolectric.buildActivity(ConsecutiveFragmentsActivity::class.java).setup().get()
        val l0 = a.fragmentAt(0)!!.layout!!
        layoutPass(l0)
        l0.fling(9000)
        pump(l0, 5)
        assertEquals(ConsecutiveLayout.SCROLL_STATE_SETTLING, l0.scrollState)

        a.selectTab(2)                                   // 惯性中切走
        assertEquals("切走后首页立即停止惯性", ConsecutiveLayout.SCROLL_STATE_IDLE, l0.scrollState)
        val stoppedScroll = l0.scrollY
        val stoppedList = listPosition(firstListOf(l0))
        val reportedAtStop = a.fragmentAt(0)!!.totalScrolled

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        a.selectTab(0)
        layoutPass(l0)
        pump(l0, 20)
        assertEquals("切回来停在离开时的位置", stoppedScroll, l0.scrollY)
        assertEquals(stoppedList, listPosition(firstListOf(l0)))
        assertEquals("切回来没有多出滚动", reportedAtStop, a.fragmentAt(0)!!.totalScrolled)
        assertEquals(ConsecutiveLayout.SCROLL_STATE_IDLE, l0.scrollState)
    }

    @Test
    fun fragments_shortTab_cannotScroll_andInnerContainerTabScrollsThrough() {
        val a = Robolectric.buildActivity(ConsecutiveFragmentsActivity::class.java).setup().get()
        a.selectTab(3)
        val l3 = a.fragmentAt(3)!!.layout!!
        layoutPass(l3)
        assertFalse("内容很短的 Tab 不能滚动", l3.canScrollVertically(1))
        assertEquals(0, l3.scrollContentBy(500))

        a.selectTab(2)
        val l2 = a.fragmentAt(2)!!.layout!!
        layoutPass(l2)
        var down = 0
        while (true) { val c = l2.scrollContentBy(500); if (c == 0) break; down += c }
        var up = 0
        while (true) { val c = l2.scrollContentBy(-500); if (c == 0) break; up -= c }
        assertTrue("消息页（含 NestedScrollView 和内层容器）能滚过全部内容：$down", down > 2 * h)
        assertEquals(down, up)
        assertEquals(0L, a.fragmentAt(2)!!.totalScrolled)
    }

    @Test
    fun fragments_recreate_restoresTabsAndEachTabsOwnPosition() {
        val controller = Robolectric.buildActivity(ConsecutiveFragmentsActivity::class.java).setup()
        var a = controller.get()
        layoutPass(a.fragmentAt(0)!!.layout!!)
        assertEquals(2500, a.fragmentAt(0)!!.layout!!.scrollContentBy(2500))
        val homeScroll = a.fragmentAt(0)!!.layout!!.scrollY
        val homeList = listPosition(firstListOf(a.fragmentAt(0)!!.layout!!))

        a.selectTab(1)
        layoutPass(a.fragmentAt(1)!!.layout!!)
        assertEquals(700, a.fragmentAt(1)!!.layout!!.scrollContentBy(700))
        val findScroll = a.fragmentAt(1)!!.layout!!.scrollY

        controller.recreate()
        a = controller.get()
        assertEquals("重建后仍然在“发现”", 1, a.current)
        val f0 = a.fragmentAt(0)!!
        val f1 = a.fragmentAt(1)!!
        assertTrue("首页仍然是隐藏的", f0.isHidden)
        assertFalse(f1.isHidden)
        assertEquals("没有重复添加 Fragment", 2, a.supportFragmentManager.fragments.size)
        layoutPass(f1.layout!!)
        assertEquals("发现页恢复了自己的位置", findScroll, f1.layout!!.scrollY)
        assertEquals("发现页的累计滚动也恢复了", 700L, f1.totalScrolled)

        a.selectTab(0)
        layoutPass(f0.layout!!)
        assertEquals("首页恢复了自己的位置（没有被别的 Tab 覆盖）", homeScroll, f0.layout!!.scrollY)
        assertEquals("首页列表恢复了自己的位置", homeList, listPosition(firstListOf(f0.layout!!)))
        assertTrue(firstListOf(f0.layout!!).layoutManager is LinearLayoutManager)
        assertEquals(R.id.tab_scroll_1, firstListOf(f0.layout!!).id)
    }
}
