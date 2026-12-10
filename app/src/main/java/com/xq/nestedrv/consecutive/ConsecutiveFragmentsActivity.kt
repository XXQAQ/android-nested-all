package com.xq.nestedrv.consecutive

import com.xq.nested.consecutive.ConsecutiveLayout
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.core.widget.NestedScrollView
import com.xq.nestedrv.R
import com.xq.nestedrv.consecutive.DemoViews.Kind
import com.xq.nestedrv.consecutive.DemoViews.block
import com.xq.nestedrv.consecutive.DemoViews.innerConsecutive
import com.xq.nestedrv.consecutive.DemoViews.list
import com.xq.nestedrv.consecutive.DemoViews.lp
import com.xq.nestedrv.consecutive.DemoViews.nestedScrollView
import com.xq.nestedrv.consecutive.DemoViews.sticky

/**
 * 多个 Fragment 用 add / show / hide 切换（类似底部导航），每个 Fragment 的根布局都是一个 ConsecutiveLayout。
 *
 * 可以检查：
 * - 切换后各个 Tab 保留自己的滚动位置；
 * - 惯性滚动中切走，再切回来不会“跳”，状态是空闲；
 * - 再次点击当前 Tab 回到顶部；
 * - “重建”按钮模拟屏幕旋转 / 进程回收：Fragment 和各自的滚动位置都能恢复。
 */
class ConsecutiveFragmentsActivity : FragmentActivity() {

    companion object {
        val TAB_TITLES = listOf("首页", "发现", "消息", "我的")
        private const val KEY_CURRENT = "current"
        fun tagOf(i: Int) = "tab$i"
    }

    var current = -1
        private set
    private lateinit var stats: TextView
    private val tabButtons = mutableListOf<Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#ECEFF1"))
        }
        val tools = LinearLayout(this).apply { setBackgroundColor(Color.WHITE) }
        fun tool(text: String, action: () -> Unit) = tools.addView(Button(this).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener { action() }
        })
        tool("重建(模拟旋转)") { recreate() }
        tool("↓3000") { currentFragment()?.layout?.smoothScrollBy(3000, 600) }
        tool("停止") { currentFragment()?.layout?.stopScroll() }
        root.addView(tools)

        stats = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#263238"))
            setTextColor(Color.parseColor("#B2FF59"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            val p = DemoViews.dp(this@ConsecutiveFragmentsActivity, 6)
            setPadding(p, p, p, p)
        }
        root.addView(stats)
        root.addView(FragmentHost(this).apply { id = R.id.fragment_container },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val tabs = LinearLayout(this).apply { setBackgroundColor(Color.WHITE) }
        TAB_TITLES.forEachIndexed { i, t ->
            val b = Button(this).apply {
                text = t
                isAllCaps = false
                setOnClickListener { selectTab(i) }
            }
            tabButtons += b
            tabs.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabs)
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // 重建时 FragmentManager 会自己恢复已添加的 Fragment 和它们的显示 / 隐藏状态，不能重复添加
        selectTab(savedInstanceState?.getInt(KEY_CURRENT, 0) ?: 0, restoring = savedInstanceState != null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_CURRENT, current)
    }

    fun fragmentAt(i: Int) = supportFragmentManager.findFragmentByTag(tagOf(i)) as? TabFragment

    fun currentFragment() = fragmentAt(current)

    /** 切换到第 i 个 Tab；再次点击当前 Tab 时回到顶部 */
    fun selectTab(i: Int, restoring: Boolean = false) {
        if (i == current && !restoring) {
            currentFragment()?.scrollToTop()
            return
        }
        if (!restoring) {
            val tx = supportFragmentManager.beginTransaction().setReorderingAllowed(true)
            fragmentAt(current)?.let { tx.hide(it) }
            val target = fragmentAt(i)
            if (target == null) tx.add(R.id.fragment_container, TabFragment.newInstance(i), tagOf(i)) else tx.show(target)
            tx.commitNow()
        }
        current = i
        tabButtons.forEachIndexed { k, b -> b.setTextColor(if (k == i) Color.parseColor("#1565C0") else Color.GRAY) }
        updateStats()
    }

    fun updateStats() {
        val f = currentFragment()
        val l = f?.layout
        stats.text = if (l == null) "Tab ${TAB_TITLES.getOrNull(current)}" else
            "Tab ${TAB_TITLES[current]} | 状态 ${DemoViews.stateName(l.scrollState)} | 容器 scrollY ${l.scrollY} | " +
                    "累计滚动 ${f.totalScrolled}\n到顶 ${l.isScrollTop()} | 到底 ${l.isScrollBottom()} | " +
                    "已创建的 Tab ${TAB_TITLES.indices.filter { fragmentAt(it) != null }.joinToString { TAB_TITLES[it] }}"
    }

    /**
     * Fragment 容器：只保存 / 恢复自己，不保存子 View。
     * 各个 Fragment 的 View 状态由 FragmentManager 分别保存；多个 Fragment 用了相同的 View id，
     * 如果窗口再按 id 统一保存一遍，后保存的会覆盖先保存的，恢复时某个 Tab 会拿到别的 Tab 的滚动位置
     */
    class FragmentHost(ctx: android.content.Context) : FrameLayout(ctx) {
        override fun dispatchSaveInstanceState(container: android.util.SparseArray<android.os.Parcelable>) =
            dispatchFreezeSelfOnly(container)

        override fun dispatchRestoreInstanceState(container: android.util.SparseArray<android.os.Parcelable>) =
            dispatchThawSelfOnly(container)
    }

    /** 每个 Tab 一个 Fragment，根布局是 ConsecutiveLayout */
    class TabFragment : Fragment() {

        companion object {
            private const val ARG_INDEX = "index"
            private const val KEY_TOTAL = "total"
            fun newInstance(i: Int) = TabFragment().apply { arguments = Bundle().apply { putInt(ARG_INDEX, i) } }
        }

        val index get() = requireArguments().getInt(ARG_INDEX)
        var layout: ConsecutiveLayout? = null
            private set
        var totalScrolled = 0L
            private set

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            totalScrolled = savedInstanceState?.getLong(KEY_TOTAL) ?: 0L
        }

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)
            outState.putLong(KEY_TOTAL, totalScrolled)
        }

        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
            val ctx = requireContext()
            val m = ViewGroup.LayoutParams.MATCH_PARENT
            val l = ConsecutiveLayout(ctx).apply { id = R.id.tab_root }    // 有 id 才能在重建后恢复滚动位置
            val title = TAB_TITLES[index]
            l.addView(block(ctx, "「$title」Fragment 的头部：这个 Fragment 的根布局就是 ConsecutiveLayout。\n" +
                    "切换 Tab 用的是 add / show / hide；再次点击当前 Tab 回到顶部。", "#90CAF9"))
            when (index) {
                0 -> {
                    l.addView(sticky(ctx, "首页 · 吸顶", "#FFB74D"))
                    l.addView(list(ctx, "首页列表", 120, "#FFFFFF"), lp())
                    l.addView(block(ctx, "首页底部", "#B0BEC5", heightDp = 160))
                }

                1 -> {
                    l.addView(list(ctx, "发现网格", 150, "#E8F5E9", Kind.GRID), lp(m))
                    l.addView(sticky(ctx, "发现 · 瀑布流", "#81C784"))
                    l.addView(list(ctx, "瀑布流", 120, "#F3E5F5", Kind.STAGGERED), lp(m))
                }

                2 -> {
                    l.addView(nestedScrollView(ctx, "消息说明", 30, "#FFFDE7"), lp())
                    l.addView(sticky(ctx, "消息 · 内层容器", "#CE93D8"))
                    l.addView(innerConsecutive(ctx), lp(m))
                    l.addView(block(ctx, "消息底部", "#B0BEC5", heightDp = 160))
                }

                else -> {
                    l.addView(block(ctx, "「我的」页内容很短，整页不能滚动（检查短内容时的行为）。", "#FFF8E1", heightDp = 300))
                    l.addView(list(ctx, "设置项", 3, "#FFFFFF"), lp())
                }
            }
            assignStableIds(l)
            l.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
                override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                    totalScrolled += dy
                    (activity as? ConsecutiveFragmentsActivity)?.updateStats()
                }

                override fun onScrollStateChanged(layout: ConsecutiveLayout, state: Int) {
                    (activity as? ConsecutiveFragmentsActivity)?.updateStats()
                }
            })
            layout = l
            return l
        }

        override fun onDestroyView() {
            super.onDestroyView()
            layout = null
        }

        fun scrollToTop() {
            val l = layout ?: return
            l.stopScroll()
            l.scrollToChild(l.getChildAt(0))
        }

        /** 直接子控件里的滚动控件按顺序给固定 id（代码生成的 id 每次不同，重建后无法恢复各自的滚动位置） */
        private fun assignStableIds(l: ConsecutiveLayout) {
            val ids = intArrayOf(R.id.tab_scroll_1, R.id.tab_scroll_2, R.id.tab_scroll_3, R.id.tab_scroll_4)
            var n = 0
            for (k in 0 until l.childCount) {
                val c = l.getChildAt(k)
                if ((c is RecyclerView || c is NestedScrollView || c is ConsecutiveLayout) && n < ids.size) c.id = ids[n++]
            }
        }
    }
}
