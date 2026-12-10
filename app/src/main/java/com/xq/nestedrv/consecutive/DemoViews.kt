package com.xq.nestedrv.consecutive

import com.xq.nested.consecutive.ConsecutiveLayout
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import kotlin.random.Random

/** 演示页共用的控件构造方法（代码构建布局，方便每个场景单独成页） */
internal object DemoViews {

    private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun lp(height: Int = WRAP, sticky: Boolean = false, scrollChildId: Int = View.NO_ID) =
        ConsecutiveLayout.LayoutParams(MATCH, height).apply {
            isSticky = sticky
            this.scrollChildId = scrollChildId
        }

    /** 普通文字块（不能滚动的控件） */
    fun block(ctx: Context, text: String, color: String, heightDp: Int = 0, tag: String? = null) =
        TextView(ctx).apply {
            this.text = text
            this.tag = tag
            setBackgroundColor(Color.parseColor(color))
            setTextColor(Color.parseColor("#212121"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            val p = dp(ctx, 16)
            setPadding(p, p, p, p)
            if (heightDp > 0) {
                gravity = Gravity.CENTER
                minHeight = dp(ctx, heightDp)
            }
        }

    /** 吸顶标题，自带吸顶的 LayoutParams */
    fun sticky(ctx: Context, text: String, color: String) = TextView(ctx).apply {
        this.text = text
        setBackgroundColor(Color.parseColor(color))
        setTextColor(Color.parseColor("#212121"))
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(ctx, 16), 0, dp(ctx, 16), 0)
        layoutParams = ConsecutiveLayout.LayoutParams(MATCH, dp(ctx, 44)).apply { isSticky = true }
    }

    enum class Kind { LINEAR, GRID, STAGGERED, REVERSE }

    fun list(
        ctx: Context,
        name: String,
        count: Int,
        color: String,
        kind: Kind = Kind.LINEAR,
        tag: String? = null,
    ) = RecyclerView(ctx).apply {
        this.tag = tag
        id = View.generateViewId()          // 有 id 才能在重建时恢复滚动位置
        layoutManager = when (kind) {
            Kind.LINEAR -> LinearLayoutManager(ctx)
            Kind.REVERSE -> LinearLayoutManager(ctx, LinearLayoutManager.VERTICAL, true)
            Kind.GRID -> GridLayoutManager(ctx, 3)
            Kind.STAGGERED -> StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
        }
        adapter = SimpleTextAdapter(name, List(count) {
            when (kind) {
                Kind.STAGGERED -> "$name $it" + "\n·".repeat(Random(it + 7).nextInt(0, 8))
                Kind.GRID -> "$name $it"
                else -> "$name 第 $it 项" + " ·".repeat(Random(it).nextInt(0, 20))
            }
        }, color, fixedHeightDp = if (kind == Kind.GRID) 72 else 0)
    }

    fun nestedScrollView(ctx: Context, name: String, paragraphs: Int, color: String, tag: String? = null) =
        NestedScrollView(ctx).apply {
            this.tag = tag
            id = View.generateViewId()
            setBackgroundColor(Color.parseColor(color))
            addView(TextView(ctx).apply {
                val p = dp(ctx, 16)
                setPadding(p, p, p, p)
                setTextColor(Color.parseColor("#424242"))
                text = (1..paragraphs).joinToString("\n\n") { "$name 第 $it 段：自己处理拖动，通过嵌套滑动与容器协调。" }
            }, FrameLayout.LayoutParams(MATCH, WRAP))
        }

    /** 包裹布局：标题 + 列表，用 scrollChildId 指定内部真正滚动的列表 */
    fun wrappedList(ctx: Context, name: String, count: Int, color: String, tag: String? = null): Pair<View, ConsecutiveLayout.LayoutParams> {
        val rv = list(ctx, name, count, color)
        val wrapper = LinearLayout(ctx).apply {
            this.tag = tag
            orientation = LinearLayout.VERTICAL
            addView(block(ctx, "包裹布局里的标题：容器通过 layout_scrollChild 找到下面的列表", "#9FA8DA"))
            addView(rv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        return wrapper to lp(MATCH, scrollChildId = rv.id)
    }

    /** 内层 ConsecutiveLayout：头部 + 列表 + 尾部 */
    fun innerConsecutive(ctx: Context, tag: String? = null) = ConsecutiveLayout(ctx).apply {
        this.tag = tag
        id = View.generateViewId()
        setBackgroundColor(Color.parseColor("#FFF3E0"))
        addView(block(ctx, "内层容器的头部：内外两层通过嵌套滑动接力", "#FFCC80"))
        addView(list(ctx, "内层列表", 50, "#FFE0B2"), lp(WRAP))
        addView(block(ctx, "内层容器的尾部", "#FFCC80", heightDp = 120))
    }

    fun stateName(state: Int) = when (state) {
        ConsecutiveLayout.SCROLL_STATE_DRAGGING -> "拖动"
        ConsecutiveLayout.SCROLL_STATE_SETTLING -> "惯性"
        else -> "空闲"
    }
}

/** 简单文字列表；点击弹提示（用于检查“惯性中按下只停住、不触发点击”） */
internal class SimpleTextAdapter(
    private val name: String,
    private val items: List<String>,
    color: String,
    private val fixedHeightDp: Int = 0,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val bg = Color.parseColor(color)

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density
        val tv = TextView(ctx).apply {
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (fixedHeightDp > 0) (fixedHeightDp * d).toInt() else ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(d.toInt(), d.toInt(), d.toInt(), d.toInt()) }
            setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
            setTextColor(Color.parseColor("#212121"))
            setBackgroundColor(bg)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
        }
        val vh = object : RecyclerView.ViewHolder(tv) {}
        tv.setOnClickListener {
            val p = vh.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) Toast.makeText(ctx, "点击了 $name 第 $p 项", Toast.LENGTH_SHORT).show()
        }
        return vh
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        (holder.itemView as TextView).text = items[position]
    }
}
