package com.xq.nestedrv

import com.xq.nested.layoutmanager.NestedViewportLayoutManager
import com.xq.nested.layoutmanager.NestedViewportGridLayoutManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

enum class DemoMode(val label: String) {
    LINEAR("线性"),
    GRID("网格"),
    /** 对照组：系统自带的 LinearLayoutManager，内层被撑开、没有复用 */
    PLAIN("普通LM(对照)"),
}

private const val GRID_SPAN = 3

class OuterAdapter(
    private var groups: MutableList<Group>,
    private val mode: DemoMode,
) : RecyclerView.Adapter<OuterAdapter.VH>() {

    /** 所有内层共用一个缓存池，跨分组复用 */
    private val sharedPool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 40) }

    fun setGroups(list: MutableList<Group>) {
        groups = list
        notifyDataSetChanged()
    }

    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.title)
        val inner: RecyclerView = v.findViewById(R.id.innerRv)
        val innerAdapter = InnerAdapter { updateTitle() }
        private val btnAdd: Button = v.findViewById(R.id.btnAdd)
        private val btnRemove: Button = v.findViewById(R.id.btnRemove)

        init {
            // 内层约束：不能有 ItemAnimator，不能 setHasFixedSize(true)（默认 false，保持不动）
            inner.itemAnimator = null
            inner.layoutManager = when (mode) {
                DemoMode.LINEAR -> NestedViewportLayoutManager()
                DemoMode.GRID -> grid()
                DemoMode.PLAIN -> LinearLayoutManager(v.context).also {
                    inner.isNestedScrollingEnabled = false
                }
            }
            inner.setRecycledViewPool(sharedPool)
            inner.adapter = innerAdapter

            // 在组头部插入一项（测试 onItemsAdded）
            btnAdd.setOnClickListener {
                innerAdapter.items.add(0, DemoData.newChild())
                innerAdapter.notifyItemInserted(0)
                updateTitle()
            }
            // 删除组的第一项（测试 onItemsRemoved）
            btnRemove.setOnClickListener {
                if (innerAdapter.items.isEmpty()) return@setOnClickListener
                innerAdapter.items.removeAt(0)
                innerAdapter.notifyItemRemoved(0)
                updateTitle()
            }
        }

        /** 3 列网格；id 能被 7 整除的 item 占满一整行，用来测试 spanSizeLookup */
        private fun grid() =
            NestedViewportGridLayoutManager(GRID_SPAN).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int) =
                        if (innerAdapter.items[position].id % 7L == 0L) GRID_SPAN else 1
                }
            }

        fun updateTitle() {
            val p = bindingAdapterPosition
            title.text = "第 $p 组 · ${innerAdapter.items.size} 项"
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_group, parent, false))

    override fun getItemCount() = groups.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val g = groups[position]
        holder.title.text = "第 $position 组 · ${g.items.size} 项"
        holder.innerAdapter.setItems(g.items)
    }
}
