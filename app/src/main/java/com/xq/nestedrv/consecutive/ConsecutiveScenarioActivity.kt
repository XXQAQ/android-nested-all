package com.xq.nestedrv.consecutive

import com.xq.nested.consecutive.ConsecutiveLayout
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.xq.nestedrv.R
import com.xq.nestedrv.consecutive.DemoViews.Kind
import com.xq.nestedrv.consecutive.DemoViews.block
import com.xq.nestedrv.consecutive.DemoViews.innerConsecutive
import com.xq.nestedrv.consecutive.DemoViews.list
import com.xq.nestedrv.consecutive.DemoViews.lp
import com.xq.nestedrv.consecutive.DemoViews.nestedScrollView
import com.xq.nestedrv.consecutive.DemoViews.sticky
import com.xq.nestedrv.consecutive.DemoViews.wrappedList

/** 单一场景的演示页：每种滑动控件 / 用法单独一页，方便逐个测试。场景由 [EXTRA_SCENARIO] 指定 */
class ConsecutiveScenarioActivity : Activity() {

    enum class Scenario(val title: String, val desc: String) {
        SINGLE_LIST("单个列表", "头部 + 一个列表 + 底部：最基本的连贯滚动"),
        MULTI_LISTS("多个列表串联", "三个列表之间夹着普通控件，惯性一条轨迹跨过所有列表"),
        NESTED_SCROLL_VIEW("NestedScrollView", "两个 NestedScrollView 与普通控件串联"),
        GRID_STAGGERED("网格 / 瀑布流", "GridLayoutManager 和 StaggeredGridLayoutManager"),
        STICKY("吸顶", "多个吸顶标题，列表钉在吸顶标题下方"),
        NESTED_CONTAINER("嵌套容器", "ConsecutiveLayout 里再放 ConsecutiveLayout"),
        REVERSE("倒序列表", "reverseLayout 的聊天式列表"),
        WRAPPED("包裹的列表", "标题 + 列表的包裹布局，用 layout_scrollChild 指定内部列表"),
        NESTED_DISABLED("关闭嵌套滑动的列表", "isNestedScrollingEnabled = false：由容器接管手势并驱动"),
        LONG_LIST("超长列表", "3000 项，压测预取和长距离惯性"),
    }

    companion object {
        const val EXTRA_SCENARIO = "scenario"

        fun intent(ctx: Context, s: Scenario) =
            Intent(ctx, ConsecutiveScenarioActivity::class.java).putExtra(EXTRA_SCENARIO, s.name)
    }

    lateinit var layout: ConsecutiveLayout
        private set
    lateinit var scenario: Scenario
        private set
    private lateinit var stats: TextView
    private var totalScrolled = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scenario = Scenario.valueOf(intent.getStringExtra(EXTRA_SCENARIO) ?: Scenario.SINGLE_LIST.name)
        title = scenario.title

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#ECEFF1"))
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(HorizontalScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(bar)
        })
        stats = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#263238"))
            setTextColor(Color.parseColor("#B2FF59"))
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            val p = DemoViews.dp(this@ConsecutiveScenarioActivity, 6)
            setPadding(p, p, p, p)
        }
        root.addView(stats)
        layout = ConsecutiveLayout(this).apply { id = R.id.demo_consecutive }
        root.addView(layout, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        build(this, scenario, layout)

        fun add(text: String, action: () -> Unit) = bar.addView(Button(this).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener { action() }
        })
        add("回顶部") { layout.scrollToChild(layout.getChildAt(0)) }
        add("↓3000") { layout.smoothScrollBy(3000, 600) }
        add("↑3000") { layout.smoothScrollBy(-3000, 600) }
        add("停止") { layout.stopScroll() }
        add("累计清零") { totalScrolled = 0; updateStats() }

        layout.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
            override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                totalScrolled += dy
                updateStats()
            }

            override fun onScrollStateChanged(layout: ConsecutiveLayout, state: Int) = updateStats()
        })
        updateStats()
    }

    private fun updateStats() {
        stats.text = "${scenario.title}：${scenario.desc}\n" +
                "状态 ${DemoViews.stateName(layout.scrollState)} | 容器 scrollY ${layout.scrollY} | " +
                "累计滚动 $totalScrolled | 到顶 ${layout.isScrollTop()} | 到底 ${layout.isScrollBottom()}"
    }

    private fun build(ctx: Context, s: Scenario, l: ConsecutiveLayout) {
        val m = ViewGroup.LayoutParams.MATCH_PARENT
        fun header(text: String) = l.addView(block(ctx, text, "#90CAF9", tag = "头部"))
        fun footer() = l.addView(block(ctx, "底部（普通控件）", "#B0BEC5", heightDp = 160, tag = "底部"))
        when (s) {
            Scenario.SINGLE_LIST -> {
                header("头部：在这里拖动由容器接管；在列表上拖动由列表自己处理，惯性由容器完成。")
                l.addView(list(ctx, "列表", 100, "#FFFFFF"), lp())
                footer()
            }

            Scenario.MULTI_LISTS -> {
                header("三个列表串联")
                l.addView(list(ctx, "列表 A", 40, "#FFFFFF"), lp())
                l.addView(block(ctx, "中间的普通控件 1", "#C5E1A5", heightDp = 200))
                l.addView(list(ctx, "列表 B", 60, "#E3F2FD"), lp())
                l.addView(block(ctx, "中间的普通控件 2", "#C5E1A5", heightDp = 200))
                l.addView(list(ctx, "列表 C", 80, "#FCE4EC"), lp())
                footer()
            }

            Scenario.NESTED_SCROLL_VIEW -> {
                header("两个 NestedScrollView")
                l.addView(nestedScrollView(ctx, "NestedScrollView A", 50, "#FFFDE7"), lp())
                l.addView(block(ctx, "中间的普通控件", "#C5E1A5", heightDp = 200))
                l.addView(nestedScrollView(ctx, "NestedScrollView B", 50, "#E0F7FA"), lp())
                footer()
            }

            Scenario.GRID_STAGGERED -> {
                header("网格 + 瀑布流")
                l.addView(list(ctx, "网格", 150, "#E8F5E9", Kind.GRID), lp(m))
                l.addView(block(ctx, "中间的普通控件", "#C5E1A5", heightDp = 160))
                l.addView(list(ctx, "瀑布流", 120, "#F3E5F5", Kind.STAGGERED), lp(m))
                footer()
            }

            Scenario.STICKY -> {
                header("多个吸顶标题：每个列表都钉在它上方的吸顶标题下面，后一个吸顶标题把前一个顶上去。")
                l.addView(sticky(ctx, "吸顶 1", "#FFB74D"))
                l.addView(list(ctx, "列表 1", 40, "#FFFFFF"), lp())
                l.addView(sticky(ctx, "吸顶 2", "#81C784"))
                l.addView(block(ctx, "吸顶 2 下面的普通控件", "#DCEDC8", heightDp = 300))
                l.addView(list(ctx, "列表 2", 40, "#E3F2FD"), lp())
                l.addView(sticky(ctx, "吸顶 3", "#CE93D8"))
                l.addView(list(ctx, "列表 3", 60, "#F3E5F5"), lp())
                footer()
            }

            Scenario.NESTED_CONTAINER -> {
                header("两个内层容器：外层先滚到内层钉住，再交给内层；惯性仍由最外层统一完成。")
                l.addView(innerConsecutive(ctx), lp(m))
                l.addView(block(ctx, "两个内层容器之间的普通控件", "#C5E1A5", heightDp = 200))
                l.addView(innerConsecutive(ctx), lp(m))
                footer()
            }

            Scenario.REVERSE -> {
                header("倒序列表：滚到这里时从视觉顶部（最早的消息）开始")
                l.addView(list(ctx, "消息", 80, "#E3F2FD", Kind.REVERSE), lp())
                footer()
            }

            Scenario.WRAPPED -> {
                header("包裹布局：按在标题上拖动由容器接管，按在列表上由列表处理")
                val (wrapper, wlp) = wrappedList(ctx, "包裹的列表", 80, "#E8EAF6")
                l.addView(wrapper, wlp)
                footer()
            }

            Scenario.NESTED_DISABLED -> {
                header("列表关闭了嵌套滑动：在列表上拖动也由容器接管、精确驱动列表")
                l.addView(list(ctx, "关闭嵌套滑动", 80, "#FFF8E1").apply { isNestedScrollingEnabled = false }, lp())
                footer()
            }

            Scenario.LONG_LIST -> {
                header("超长列表")
                l.addView(list(ctx, "长列表", 3000, "#FCE4EC"), lp(m))
                footer()
            }
        }
    }
}
