package com.xq.nested.layoutmanager

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.RecyclerView

/**
 * 给“纵向 RecyclerView 里嵌套的纵向 RecyclerView”用的 LayoutManager，内层用普通 RecyclerView 即可：
 *
 *     innerRv.layoutManager = NestedViewportLayoutManager()
 *
 * - 对外层报告内容总高度（等价于 wrap_content）；
 * - 只摆放落在外层可视区（含上下预留）里的 item，其余回收，View 复用不失效。
 *
 * 核心原则：屏幕上和屏幕上方的 item 必须是精确高度，只有屏幕下方的 item 可以用估算值，
 * 这样估算值的修正永远发生在屏幕外，不会跳动，也不需要滚动补偿。
 *
 * 测量时机（懒测量）：
 * 1. 组首次出现（从下方进入 / 页面初始）：从开头往下测满“一屏 + 预留”，其余估算；
 * 2. 组从屏幕上方进入：整组测量（它整个在屏幕上方，必须精确）；
 * 3. 组内往下滚动：新进入可视区 + 预留区的 item 当场测量；
 * 4. 跳转：[requireExactUpTo] 先把目标之前的项测完（见 [NestedScrollHelper]）。
 *
 * 使用约束（由使用方保证，本类不做运行时检查）：
 * - bind 之后 item 高度不能再变（例如异步图片撑高），需要的话请提前按宽高比占位。
 * - 内层【不能】setHasFixedSize(true)：
 *   hasFixedSize 表示“内容变化不影响尺寸”，notifyItemInserted / Removed / Changed 时
 *   RecyclerView 只对内层自身重新布局，不重新测量、也不通知外层，内层高度就不会随内容更新
 *   （插入后内容被裁剪或压住下一组，删除后底部留空白）。
 * - 内层【必须】itemAnimator = null：
 *   动画期间 item 靠 translationY 慢慢移动、被删的 item 作为隐藏 View 保留，
 *   但内层总高度在布局时就立刻改变，外层无法跟着动画同步，会出现重叠或裁剪；
 *   按缓存位置摆放 item 的逻辑也没有处理动画中的状态。
 *
 * 推荐的内层配置：
 *
 *     innerRv.itemAnimator = null
 *     innerRv.setHasFixedSize(false)   // 默认就是 false，不要改成 true
 *     innerRv.layoutManager = NestedViewportLayoutManager()
 */
class NestedViewportLayoutManager @JvmOverloads constructor(
    /** 还没测量过任何 item 时使用的估算高度，<= 0 表示 80dp */
    private val estimatedItemHeightPx: Int = 0,
    /** 可视区上下额外预布局的距离，< 0 表示外层高度的一半 */
    private val extraSpacePx: Int = -1,
) : RecyclerView.LayoutManager(), NestedViewportLayout {

    private var rv: RecyclerView? = null
    private var heights = IntArray(0)      // 每项高度（含 margin + decoration），-1 = 未测量
    private var offsets = IntArray(1)      // offsets[i] = 第 i 项 top（未测量项按估算值），offsets[n] = 总高
    private var offsetsDirty = true
    private var cacheWidth = -1
    private var laidFirst = -1
    private var laidLast = -1
    private var freshlyAttached = false    // attach 之后还没完成过一次布局
    private var pendingExactUpTo = -1
    private var syncing = false
    private var remeasurePosted = false
    private val tmpRect = Rect()

    // ---------------- 调试信息 ----------------

    override val measuredItemCount: Int get() = heights.count { it >= 0 }

    override val knownItemCount: Int get() = heights.size

    override val laidOutRange: IntRange get() = if (laidFirst < 0) IntRange.EMPTY else laidFirst..laidLast

    private var syncs = 0
    override val syncCount: Int get() = syncs

    // ---------------- 基本设置 ----------------

    override fun generateDefaultLayoutParams() = RecyclerView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    override fun isAutoMeasureEnabled() = false
    override fun canScrollHorizontally() = false

    /** 平时不可滚动（触摸交给外层）；只在 [syncWithViewport] 借用 scrollBy 时临时打开 */
    override fun canScrollVertically() = syncing

    // ---------------- attach / detach ----------------

    /** 每帧绘制前检查可视区是否变化：覆盖外层滚动、scrollTo、item 动画等所有情况 */
    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        syncWithViewport()
        true
    }

    override fun onAttachedToWindow(view: RecyclerView) {
        super.onAttachedToWindow(view)
        rv = view
        freshlyAttached = true
        view.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        observe(view.adapter)
    }

    override fun onDetachedFromWindow(view: RecyclerView, recycler: RecyclerView.Recycler) {
        super.onDetachedFromWindow(view, recycler)
        view.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        // 外层 item 滑出屏幕：把内层 View 还给缓存池（共享池时可跨分组复用）
        removeAndRecycleAllViews(recycler)
        laidFirst = -1; laidLast = -1
        requestLayout()            // 重新 attach 时强制走一次测量和布局
        rv = null
    }

    // ---------------- 高度缓存失效 ----------------

    /**
     * notifyDataSetChanged 要在通知的那一刻就清缓存。如果等 onItemsChanged，
     * 它在 onMeasure 之后才回调，会把刚测好的高度清掉、导致整组重测。
     */
    private var observedAdapter: RecyclerView.Adapter<*>? = null
    private val dataObserver = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() = invalidateAll()
    }

    private fun observe(adapter: RecyclerView.Adapter<*>?) {
        if (observedAdapter === adapter) return
        observedAdapter?.unregisterAdapterDataObserver(dataObserver)
        observedAdapter = adapter
        adapter?.registerAdapterDataObserver(dataObserver)
    }

    private fun invalidateAll() {
        heights = IntArray(0); offsetsDirty = true
    }

    override fun onAdapterChanged(
        oldAdapter: RecyclerView.Adapter<*>?, newAdapter: RecyclerView.Adapter<*>?
    ) {
        invalidateAll()
        observe(newAdapter)
    }

    // notifyDataSetChanged 已由 dataObserver 处理，这里不能再清
    override fun onItemsChanged(recyclerView: RecyclerView) = Unit

    override fun onItemsMoved(recyclerView: RecyclerView, from: Int, to: Int, itemCount: Int) =
        invalidateAll()

    override fun onItemsAdded(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) {
        if (positionStart > heights.size) return invalidateAll()
        heights = heights.copyOfRange(0, positionStart) + IntArray(itemCount) { -1 } +
                heights.copyOfRange(positionStart, heights.size)
        offsetsDirty = true
    }

    override fun onItemsRemoved(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) {
        if (positionStart + itemCount > heights.size) return invalidateAll()
        heights = heights.copyOfRange(0, positionStart) +
                heights.copyOfRange(positionStart + itemCount, heights.size)
        offsetsDirty = true
    }

    override fun onItemsUpdated(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) {
        for (i in positionStart until minOf(positionStart + itemCount, heights.size)) heights[i] = -1
        offsetsDirty = true
    }

    private fun ensureSize(n: Int) {
        if (heights.size != n) {
            heights = IntArray(n) { -1 }; offsetsDirty = true
        }
    }

    // ---------------- 测量 ----------------

    override fun onMeasure(
        recycler: RecyclerView.Recycler, state: RecyclerView.State, widthSpec: Int, heightSpec: Int
    ) {
        val w = RecyclerView.LayoutManager.chooseSize(widthSpec, paddingLeft + paddingRight, minimumWidth)
        if (w != cacheWidth) {
            invalidateAll(); cacheWidth = w
        }
        val n = state.itemCount
        ensureSize(n)

        if (isEnteringFromTop()) {
            measurePrefix(recycler, w, untilIndex = n - 1, extraY = 0)        // 整组测量
        } else {
            measurePrefix(recycler, w, untilIndex = pendingExactUpTo, extraY = screenSpan())
        }

        ensureOffsets()
        val desired = offsets[n] + paddingTop + paddingBottom
        setMeasuredDimension(w, RecyclerView.LayoutManager.chooseSize(heightSpec, desired, minimumHeight))
    }

    /**
     * 从第 0 项开始测量（已测量的跳过）：至少测到 [untilIndex]，
     * 并在那之后再往下测 [extraY] 的距离。untilIndex < 0 时只测 [extraY] 的距离。
     */
    private fun measurePrefix(recycler: RecyclerView.Recycler, w: Int, untilIndex: Int, extraY: Int) {
        val n = heights.size
        var limitY = if (untilIndex < 0) extraY else Int.MAX_VALUE
        var y = 0
        var i = 0
        while (i < n) {
            if (i > untilIndex && y >= limitY) break
            if (heights[i] < 0) {
                val v = recycler.getViewForPosition(i)
                heights[i] = measureItem(v, w)
                recycler.recycleView(v)
                offsetsDirty = true
            }
            y += heights[i]
            if (i == untilIndex) limitY = y + extraY
            i++
        }
    }

    private fun measureItem(child: View, parentWidth: Int): Int {
        val lp = child.layoutParams as RecyclerView.LayoutParams
        calculateItemDecorationsForChild(child, tmpRect)
        val wUsed = paddingLeft + paddingRight + lp.leftMargin + lp.rightMargin +
                tmpRect.left + tmpRect.right
        val hUsed = lp.topMargin + lp.bottomMargin + tmpRect.top + tmpRect.bottom
        val wSpec = RecyclerView.LayoutManager.getChildMeasureSpec(
            parentWidth, View.MeasureSpec.EXACTLY, wUsed, lp.width, false
        )
        val hSpec = RecyclerView.LayoutManager.getChildMeasureSpec(
            0, View.MeasureSpec.UNSPECIFIED, hUsed, lp.height, true
        )
        child.measure(wSpec, hSpec)
        return child.measuredHeight + hUsed
    }

    /** 未测量项按已测项的平均高度估算 */
    private fun ensureOffsets() {
        if (!offsetsDirty && offsets.size == heights.size + 1) return
        var sum = 0L
        var cnt = 0
        for (h in heights) if (h >= 0) {
            sum += h; cnt++
        }
        val estimate = if (cnt > 0) (sum / cnt).toInt() else defaultEstimate()
        offsets = IntArray(heights.size + 1)
        for (i in heights.indices) {
            offsets[i + 1] = offsets[i] + if (heights[i] >= 0) heights[i] else estimate
        }
        offsetsDirty = false
    }

    private fun defaultEstimate(): Int = when {
        estimatedItemHeightPx > 0 -> estimatedItemHeightPx
        else -> ((rv?.resources?.displayMetrics?.density ?: 2f) * 80).toInt()
    }

    // ---------------- 布局 ----------------

    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        if (state.isPreLayout) return
        fill(recycler, state)
        freshlyAttached = false
    }

    override fun onLayoutCompleted(state: RecyclerView.State) {
        super.onLayoutCompleted(state)
        pendingExactUpTo = -1
    }

    /** 只在 [syncWithViewport] 期间被调用：借滚动回调拿到 Recycler 做增量布局，不移动任何内容 */
    override fun scrollVerticallyBy(
        dy: Int, recycler: RecyclerView.Recycler, state: RecyclerView.State
    ): Int {
        if (syncing) {
            fill(recycler, state)
            syncs++
        }
        return 0
    }

    /**
     * 从第 0 项往下，摆放与可视区相交的 item；可视区及其上方遇到未测量的项当场测量。
     * 已经 attach 的 View 会从 scrap 里取回，不会重新 bind。
     */
    private fun fill(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        val n = state.itemCount
        if (n == 0) {
            removeAndRecycleAllViews(recycler)
            laidFirst = -1; laidLast = -1
            return
        }
        val w = width
        if (w != cacheWidth) {
            invalidateAll(); cacheWidth = w
        }
        ensureSize(n)
        ensureOffsets()
        val oldTotal = offsets[n]

        detachAndScrapAttachedViews(recycler)
        val vp = viewport()
        var first = -1
        var last = -1
        var y = 0
        var i = 0
        while (i < n && y < vp[1]) {
            val known = heights[i]
            if (known >= 0 && y + known <= vp[0]) {        // 已测量且在可视区上方：跳过
                y += known; i++; continue
            }
            val v = recycler.getViewForPosition(i)
            val h = measureItem(v, w)
            if (h != heights[i]) {
                heights[i] = h; offsetsDirty = true
            }
            if (y + h <= vp[0]) {
                recycler.recycleView(v)                     // 测完发现在可视区上方
            } else {
                addView(v)
                val lp = v.layoutParams as RecyclerView.LayoutParams
                val itemW = getDecoratedMeasuredWidth(v) + lp.leftMargin + lp.rightMargin
                // 宽度不满时：LTR 靠左，RTL 靠右（与 LinearLayoutManager 一致）
                val left = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                    width - paddingRight - itemW
                } else paddingLeft
                layoutDecoratedWithMargins(v, left, paddingTop + y, left + itemW, paddingTop + y + h)
                if (first < 0) first = i
                last = i
            }
            y += h
            i++
        }
        // 滚动回调里 RecyclerView 不会帮我们回收剩下的 scrap，手动回收
        for (vh in recycler.scrapList.toList()) recycler.recycleView(vh.itemView)

        laidFirst = first; laidLast = last
        ensureOffsets()
        if (offsets[n] != oldTotal) scheduleRemeasure()
    }

    /** 总高度变了：下一帧重新测量，让外层按新高度排版（修正发生在屏幕下方，不会跳） */
    private fun scheduleRemeasure() {
        if (remeasurePosted) return
        remeasurePosted = true
        postOnAnimation {
            remeasurePosted = false
            requestLayout()
        }
    }

    // ---------------- 可视区 ----------------

    private class Location(val outer: RecyclerView, val itemView: View, val offset: Float)

    /** 找到外层 RecyclerView、外层的 item View，以及内层顶部相对外层顶部的偏移 */
    private fun locate(): Location? {
        var offset = 0f
        var v: View = rv ?: return null
        while (true) {
            offset += v.top + v.translationY
            val p = v.parent as? View ?: return null
            if (p is RecyclerView) return Location(p, v, offset)
            offset -= p.scrollY
            v = p
        }
    }

    private fun outerHeight(loc: Location?): Int {
        val h = loc?.outer?.height ?: 0
        return if (h > 0) h else (rv?.resources?.displayMetrics?.heightPixels ?: 2000)
    }

    private fun extraSpace(outerHeight: Int) = if (extraSpacePx >= 0) extraSpacePx else outerHeight / 2

    /** 组从下方进入时，它能露出的部分一定在 [0, 一屏 + 预留) 内 */
    private fun screenSpan(): Int {
        val h = outerHeight(locate())
        return h + extraSpace(h)
    }

    /** 内层在外层可视窗口（含预留）中的区间，内层内容坐标 [top, bottom) */
    private fun viewport(): IntArray {
        val loc = locate() ?: return intArrayOf(Int.MIN_VALUE / 2, Int.MAX_VALUE / 2)
        val h = outerHeight(loc)
        val extra = extraSpace(h)
        return intArrayOf(
            (-loc.offset).toInt() - paddingTop - extra,
            (h - loc.offset).toInt() - paddingTop + extra
        )
    }

    /**
     * 外层往上填充时会 addView(view, 0)，并且先加入再测量，
     * 所以首次测量时 item 在外层的 index 为 0（且不是唯一子 View）= 从屏幕上方进入。
     */
    private fun isEnteringFromTop(): Boolean {
        if (!freshlyAttached) return false
        val loc = locate() ?: return false
        return loc.outer.childCount > 1 && loc.outer.indexOfChild(loc.itemView) == 0
    }

    /** 满足 offsets[i+1] > y 的最小 i（底部在 y 之下的第一项） */
    private fun firstIndex(y: Int): Int {
        var lo = 0
        var hi = heights.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (offsets[mid + 1] > y) hi = mid else lo = mid + 1
        }
        return lo
    }

    /** 满足 offsets[i] < y 的最大 i（顶部在 y 之上的最后一项） */
    private fun lastIndex(y: Int): Int {
        var lo = -1
        var hi = heights.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (offsets[mid] < y) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun needsFill(): Boolean {
        if (heights.isEmpty()) return laidFirst >= 0
        ensureOffsets()
        val vp = viewport()
        var f = firstIndex(vp[0])
        var l = lastIndex(vp[1])
        if (f > l) {
            f = -1; l = -1
        }
        return f != laidFirst || l != laidLast
    }

    /**
     * 可视区变化时增量更新：临时打开 canScrollVertically，用 scrollBy 触发
     * [scrollVerticallyBy] 拿到 Recycler。滚动流程中 requestLayout 会被拦截，外层不会整体重排。
     */
    private fun syncWithViewport() {
        val v = rv ?: return
        if (syncing || v.adapter == null || v.isLayoutRequested || !v.isLaidOut || v.isComputingLayout) return
        if (!needsFill()) return
        syncing = true
        try {
            v.scrollBy(0, 1)
        } finally {
            syncing = false
        }
    }

    // ---------------- 对外 API ----------------

    override fun requireExactUpTo(position: Int) {
        pendingExactUpTo = position
        requestLayout()
    }

    override fun offsetOfPosition(position: Int): Int {
        ensureOffsets()
        return paddingTop + offsets[position.coerceIn(0, heights.size)]
    }
}
