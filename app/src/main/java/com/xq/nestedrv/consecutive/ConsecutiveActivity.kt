package com.xq.nestedrv.consecutive

import com.xq.nested.consecutive.ConsecutiveLayout
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.xq.nestedrv.R
import kotlin.random.Random

/**
 * ConsecutiveLayout 演示页：把容器支持的所有滑动控件都挂上，方便充分测试。
 * 线性列表、横向列表、NestedScrollView、网格、瀑布流、短列表、
 * 嵌套容器、倒序列表、包裹的列表、长列表，外加 4 个吸顶标题。
 */
class ConsecutiveActivity : Activity() {

    private lateinit var layout: ConsecutiveLayout
    private lateinit var stats: TextView
    private var totalScrolled = 0L
    private var toast: Toast? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_consecutive)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        layout = findViewById(R.id.consecutive)
        stats = findViewById(R.id.stats)

        setupLists()
        setupText()
        setupButtons()

        layout.addOnScrollListener(object : ConsecutiveLayout.OnScrollListener {
            override fun onScrolled(layout: ConsecutiveLayout, dy: Int) {
                totalScrolled += dy
                updateStats()
            }

            override fun onScrollStateChanged(layout: ConsecutiveLayout, state: Int) = updateStats()
        })
        updateStats()
    }

    // ---------------- 各个列表 ----------------

    private fun setupLists() {
        // 线性列表：高度不固定，可侧滑删除
        val linear = findViewById<RecyclerView>(R.id.listLinear)
        val linearAdapter = TextAdapter("线性", MutableList(60) { "第 $it 项 · " + "高度不固定 ".repeat(Random(it).nextInt(1, 12)) }, "#FFFFFF")
        linear.layoutManager = LinearLayoutManager(this)
        linear.adapter = linearAdapter
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) = linearAdapter.removeAt(vh.bindingAdapterPosition)
        }).attachToRecyclerView(linear)

        // 横向列表
        val horizontal = findViewById<RecyclerView>(R.id.listHorizontal)
        horizontal.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        horizontal.adapter = ChipAdapter(40)

        // 网格：3 列，每 10 项一个整行标题
        val grid = findViewById<RecyclerView>(R.id.listGrid)
        val gridItems = MutableList(150) { if (it % 10 == 0) "—— 网格分组 ${it / 10} ——" else "网格 $it" }
        grid.layoutManager = GridLayoutManager(this, 3).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (position % 10 == 0) 3 else 1
            }
        }
        grid.adapter = TextAdapter("网格", gridItems, "#E8F5E9", fixedHeightDp = 72)

        // 瀑布流：2 列，高度不固定
        val staggered = findViewById<RecyclerView>(R.id.listStaggered)
        staggered.layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
        staggered.adapter = TextAdapter("瀑布流", MutableList(120) { "瀑布流 $it" + "\n·".repeat(Random(it + 7).nextInt(0, 8)) }, "#F3E5F5")

        // 短列表：不足一屏
        val short = findViewById<RecyclerView>(R.id.listShort)
        short.layoutManager = LinearLayoutManager(this)
        short.adapter = TextAdapter("短列表", MutableList(4) { "短列表 $it（不足一屏，不能滚动，当普通控件处理）" }, "#FFF8E1")

        // 内层容器里的列表
        val inner = findViewById<RecyclerView>(R.id.listInner)
        inner.layoutManager = LinearLayoutManager(this)
        inner.adapter = TextAdapter("内层", MutableList(60) { "内层容器的列表 $it" }, "#FFE0B2")

        // 倒序列表（聊天式）
        val reverse = findViewById<RecyclerView>(R.id.listReverse)
        reverse.layoutManager = LinearLayoutManager(this, LinearLayoutManager.VERTICAL, true)
        reverse.adapter = TextAdapter("倒序", MutableList(80) { "消息 $it" + if (it == 0) "（最新，最底部）" else if (it == 79) "（最早，最顶部）" else "" }, "#E3F2FD")

        // 包裹布局里的列表（layout_scrollChild 指定）
        val wrapped = findViewById<RecyclerView>(R.id.listWrapped)
        wrapped.layoutManager = LinearLayoutManager(this)
        wrapped.adapter = TextAdapter("包裹", MutableList(80) { "包裹布局里的列表 $it" }, "#E8EAF6")

        // 长列表
        val long = findViewById<RecyclerView>(R.id.listLong)
        long.layoutManager = LinearLayoutManager(this)
        long.adapter = TextAdapter("长列表", MutableList(800) { "长列表 $it" + " ·".repeat(Random(it + 99).nextInt(0, 30)) }, "#FCE4EC")
    }

    private fun setupText() {
        findViewById<TextView>(R.id.nsvText).text =
            (1..60).joinToString("\n\n") { "NestedScrollView 第 $it 段：自己处理拖动，通过嵌套滑动与容器协调。" }
    }

    // ---------------- 按钮 ----------------

    private fun setupButtons() {
        val bar = findViewById<LinearLayout>(R.id.buttons)
        fun add(text: String, action: () -> Unit) {
            bar.addView(Button(this).apply {
                this.text = text
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                setPadding(24, 0, 24, 0)
                setOnClickListener { action() }
            })
        }
        add("↓3000") { layout.smoothScrollBy(3000, 600) }
        add("↑3000") { layout.smoothScrollBy(-3000, 600) }
        add("停止") { layout.stopScroll() }
        // 每个带 tag 的区块一个跳转按钮
        for (i in 0 until layout.childCount) {
            val c = layout.getChildAt(i)
            val tag = c.tag as? String ?: continue
            add(tag) { layout.scrollToChild(c) }
        }
    }

    // ---------------- 统计 ----------------

    private fun currentSection(): String {
        val top = layout.scrollY + layout.paddingTop
        for (i in 0 until layout.childCount) {
            val c = layout.getChildAt(i)
            if ((c.layoutParams as ConsecutiveLayout.LayoutParams).isSticky) continue
            if (c.bottom > top) return (c.tag as? String) ?: "（未命名）"
        }
        return "-"
    }

    private fun updateStats() {
        val state = when (layout.scrollState) {
            ConsecutiveLayout.SCROLL_STATE_DRAGGING -> "拖动"
            ConsecutiveLayout.SCROLL_STATE_SETTLING -> "惯性"
            else -> "空闲"
        }
        stats.text = "状态 $state | 当前区块 ${currentSection()} | 容器 scrollY ${layout.scrollY}\n" +
                "累计滚动(跳转不计入) $totalScrolled | 到顶 ${layout.isScrollTop()} | 到底 ${layout.isScrollBottom()}"
    }

    private fun toast(text: String) {
        toast?.cancel()
        toast = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    // ---------------- 适配器 ----------------

    private inner class TextAdapter(
        private val name: String,
        val items: MutableList<String>,
        color: String,
        private val fixedHeightDp: Int = 0,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val bg = Color.parseColor(color)

        fun removeAt(pos: Int) {
            if (pos !in items.indices) return
            items.removeAt(pos)
            notifyItemRemoved(pos)
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val d = parent.resources.displayMetrics.density
            val tv = TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    if (fixedHeightDp > 0) (fixedHeightDp * d).toInt() else ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins((1 * d).toInt(), (1 * d).toInt(), (1 * d).toInt(), (1 * d).toInt()) }
                setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(Color.parseColor("#212121"))
                setBackgroundColor(bg)
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
            }
            val vh = object : RecyclerView.ViewHolder(tv) {}
            tv.setOnClickListener {
                val p = vh.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) toast("点击了 $name 第 $p 项")
            }
            return vh
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder.itemView as TextView).text = items[position]
        }
    }

    private inner class ChipAdapter(val count: Int) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = count

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val d = parent.resources.displayMetrics.density
            val tv = TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams((130 * d).toInt(), ViewGroup.LayoutParams.MATCH_PARENT)
                    .apply { setMargins((6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt()) }
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                isClickable = true
            }
            val vh = object : RecyclerView.ViewHolder(tv) {}
            tv.setOnClickListener { toast("点击了 横向 ${vh.bindingAdapterPosition}") }
            return vh
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val tv = holder.itemView as TextView
            tv.text = "横向 $position"
            tv.setBackgroundColor(Color.HSVToColor(floatArrayOf(position * 37f % 360, 0.5f, 0.75f)))
            tv.visibility = View.VISIBLE
        }
    }
}
