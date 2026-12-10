package com.xq.nestedrv

import com.xq.nested.layoutmanager.NestedViewportLayout
import com.xq.nested.layoutmanager.NestedScrollHelper
import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : Activity() {

    private lateinit var outerRv: RecyclerView
    private lateinit var statsView: TextView
    private lateinit var btnMode: Button
    private lateinit var adapter: OuterAdapter

    private var groups = DemoData.generate(seed = 42)
    private var mode = DemoMode.LINEAR

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            updateStats()
            handler.postDelayed(this, 300)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        outerRv = findViewById(R.id.outerRv)
        statsView = findViewById(R.id.stats)
        btnMode = findViewById(R.id.btnMode)
        outerRv.layoutManager = LinearLayoutManager(this)
        outerRv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = updateStats()
        })
        setupAdapter()

        btnMode.setOnClickListener {
            mode = DemoMode.entries[(mode.ordinal + 1) % DemoMode.entries.size]
            setupAdapter()
        }
        findViewById<CheckBox>(R.id.cbAsync).setOnCheckedChangeListener { _, checked ->
            Stats.asyncHeight = checked
        }
        findViewById<Button>(R.id.btnRefresh).setOnClickListener {
            groups = DemoData.generate()
            Stats.reset()
            adapter.setGroups(groups)
        }
        findViewById<Button>(R.id.btnJump).setOnClickListener { jumpRandom() }
        findViewById<Button>(R.id.btnTop).setOnClickListener { outerRv.scrollToPosition(0) }
        findViewById<Button>(R.id.btnConsecutive).setOnClickListener {
            startActivity(android.content.Intent(this, com.xq.nestedrv.consecutive.ConsecutiveActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    private fun setupAdapter() {
        Stats.reset()
        adapter = OuterAdapter(groups, mode)
        outerRv.adapter = adapter
        btnMode.text = "模式: ${mode.label}"
    }

    private fun updateStats() {
        var attached = 0
        var syncs = 0
        val detail = StringBuilder()
        for (i in 0 until outerRv.childCount) {
            val vh = outerRv.getChildViewHolder(outerRv.getChildAt(i)) as? OuterAdapter.VH ?: continue
            attached += vh.inner.childCount
            val lm = vh.inner.layoutManager
            if (lm is NestedViewportLayout) {
                syncs += lm.syncCount
                val r = lm.laidOutRange
                detail.append(" 组").append(vh.bindingAdapterPosition)
                    .append(" 已测").append(lm.measuredItemCount).append('/').append(lm.knownItemCount)
                    .append(" 布局").append(if (r.isEmpty()) "-" else "${r.first}-${r.last}")
                    .append(';')
            }
        }
        val total = groups.sumOf { it.items.size }
        statsView.text = "VH创建 ${Stats.created} | bind ${Stats.bound} | 挂载内层View $attached | " +
                "总子项 $total | 增量布局 $syncs\n$detail"
    }

    /** 随机跳到某组的某一项，并高亮 */
    private fun jumpRandom() {
        val candidates = groups.indices.filter { groups[it].items.isNotEmpty() }
        if (candidates.isEmpty()) return
        val g = candidates.random()
        val i = groups[g].items.indices.random()
        Stats.highlightId = groups[g].items[i].id
        Toast.makeText(this, "跳转到 第 $g 组 第 $i 项", Toast.LENGTH_SHORT).show()

        val margin = (80 * resources.displayMetrics.density).toInt()
        NestedScrollHelper.scrollTo(outerRv, g, i, margin) { vh -> (vh as? OuterAdapter.VH)?.inner }
    }
}
