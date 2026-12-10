package com.xq.nestedrv

import android.graphics.Color
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class InnerAdapter(
    private val onCountChanged: () -> Unit,
) : RecyclerView.Adapter<InnerAdapter.VH>() {

    var items: MutableList<ChildItem> = mutableListOf()
        private set

    fun setItems(list: MutableList<ChildItem>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val text: TextView = v.findViewById(R.id.text)
        val block: View = v.findViewById(R.id.block)
        var pending: Runnable? = null
    }

    companion object {
        private const val TAG = "NestedRv"
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        Stats.created++
        Log.d(TAG, "onCreateViewHolder 累计创建VH ${Stats.created}")
        val vh = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_child, parent, false))
        // 点击：展开/收起（测试 notifyItemChanged → 单项高度变化）
        vh.itemView.setOnClickListener {
            val p = vh.bindingAdapterPosition
            if (p == RecyclerView.NO_POSITION) return@setOnClickListener
            items[p].expanded = !items[p].expanded
            notifyItemChanged(p)
        }
        // 长按：删除（测试 notifyItemRemoved）
        vh.itemView.setOnLongClickListener {
            val p = vh.bindingAdapterPosition
            if (p == RecyclerView.NO_POSITION) return@setOnLongClickListener false
            items.removeAt(p)
            notifyItemRemoved(p)
            onCountChanged()
            true
        }
        return vh
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        Stats.bound++
        val item = items[position]
        Log.d(
            TAG,
            "onBindViewHolder pos=$position id=${item.id} | 本组共 ${items.size} 项" +
                    " | 累计创建VH ${Stats.created} | 累计bind ${Stats.bound}"
        )
        val d = holder.itemView.resources.displayMetrics.density

        holder.text.text = buildString {
            append("#").append(item.id).append("  pos=").append(position).append('\n')
            append(item.text)
            if (item.expanded) append("\n\n【已展开】").append(item.text.repeat(3))
        }
        holder.itemView.setBackgroundColor(
            if (item.id == Stats.highlightId) Color.parseColor("#FFF59D") else Color.WHITE
        )

        holder.pending?.let { holder.block.removeCallbacks(it) }
        holder.pending = null
        val base = item.blockHeightDp + if (item.asyncGrowDp > 0) 4 else 0
        setBlockHeight(holder, base, d, item.color)

        // 模拟图片异步加载：bind 之后一段时间高度才变成最终值
        if (Stats.asyncHeight && item.asyncGrowDp > 0) {
            val r = Runnable { setBlockHeight(holder, base + item.asyncGrowDp, d, item.color) }
            holder.pending = r
            holder.block.postDelayed(r, 400)
        } else if (item.asyncGrowDp > 0) {
            setBlockHeight(holder, base + item.asyncGrowDp, d, item.color)
        }
    }

    private fun setBlockHeight(holder: VH, dp: Int, density: Float, color: Int) {
        val lp = holder.block.layoutParams
        lp.height = (dp * density).toInt()
        holder.block.layoutParams = lp
        holder.block.visibility = if (dp > 0) View.VISIBLE else View.GONE
        holder.block.setBackgroundColor(color)
    }
}
