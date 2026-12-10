package com.xq.nested.layoutmanager

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * [NestedViewportLayoutManager] 的网格版本：嵌套在纵向 RecyclerView 里的纵向网格。
 *
 *     innerRv.itemAnimator = null
 *     innerRv.layoutManager = NestedViewportGridLayoutManager(spanCount = 3).apply {
 *         spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
 *             override fun getSpanSize(position: Int) = ...
 *         }
 *     }
 *
 * 与线性版本的原理、测量时机、使用约束完全相同（见 [NestedViewportLayoutManager] 的说明），区别是以“行”为单位：
 * - 按 [spanSizeLookup] 把 item 分行（规则同 GridLayoutManager：放不下就换行）；
 * - 行高 = 该行 item 的最大高度；高度为 match_parent 的 item 会被拉伸到行高，其余顶部对齐；
 * - 测量、估算、可视区判断、跳转都按行进行。
 *
 * 使用约束（由使用方保证，本类不做运行时检查）：
 * - bind 之后 item 高度不能再变；
 * - 内层【不能】setHasFixedSize(true)，【必须】itemAnimator = null（原因见线性版本说明）；
 * - [spanSizeLookup] 返回值必须只取决于数据，数据变化时要 notify。
 *
 * 支持 RTL：内层 RecyclerView 的 layoutDirection 为 RTL 时，第 0 列在最右边。
 */
class NestedViewportGridLayoutManager @JvmOverloads constructor(
    spanCount: Int,
    /** 还没测量过任何行时使用的估算行高，<= 0 表示 80dp */
    private val estimatedRowHeightPx: Int = 0,
    /** 可视区上下额外预布局的距离，< 0 表示外层高度的一半 */
    private val extraSpacePx: Int = -1,
) : RecyclerView.LayoutManager(), NestedViewportLayout {

    var spanCount: Int = spanCount.coerceAtLeast(1)
        set(value) {
            val v = value.coerceAtLeast(1)
            if (v == field) return
            field = v
            invalidateAll()
            requestLayout()
        }

    var spanSizeLookup: GridLayoutManager.SpanSizeLookup = GridLayoutManager.DefaultSpanSizeLookup()
        set(value) {
            field = value
            invalidateAll()
            requestLayout()
        }

    private var rv: RecyclerView? = null

    // 行结构：rowStart[r] = 第 r 行第一个 position，rowStart[rows] = itemCount
    private var rowStart = IntArray(1)
    private var rowHeights = IntArray(0)   // 每行高度，-1 = 未测量
    private var rowOffsets = IntArray(1)   // rowOffsets[r] = 第 r 行 top（未测量行按估算值），rowOffsets[rows] = 总高
    private val rows: Int get() = rowHeights.size

    private var structureDirty = true
    private var keepRowsBefore = Int.MAX_VALUE        // 重建行结构时，只保留结束 position <= 它的行高
    private val updatedRanges = ArrayList<IntRange>() // notifyItemChanged 的范围，对应行要重测
    private var offsetsDirty = true

    private var cacheWidth = -1
    private var laidFirstRow = -1
    private var laidLastRow = -1
    private var freshlyAttached = false
    private var pendingExactUpTo = -1
    private var syncing = false
    private var remeasurePosted = false

    private val tmpRect = Rect()
    private var borders = IntArray(0)                  // 列边界，borders[i] = 第 i 列左边界
    private val rowViews = ArrayList<View>()
    private var rowSpanIndex = IntArray(0)             // rowViews[k] 所在起始列

    // ---------------- 调试信息 ----------------

    override val measuredItemCount: Int
        get() {
            var c = 0
            for (r in 0 until rows) if (rowHeights[r] >= 0) c += rowStart[r + 1] - rowStart[r]
            return c
        }

    override val knownItemCount: Int get() = rowStart[rowStart.size - 1]

    override val laidOutRange: IntRange
        get() {
            if (laidFirstRow < 0 || laidLastRow + 1 >= rowStart.size) return IntRange.EMPTY
            return rowStart[laidFirstRow] until rowStart[laidLastRow + 1]
        }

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
        removeAndRecycleAllViews(recycler)
        laidFirstRow = -1; laidLastRow = -1
        requestLayout()
        rv = null
    }

    // ---------------- 缓存失效 ----------------

    /** notifyDataSetChanged 在通知时立即清缓存（等 onItemsChanged 会在测量之后才回调，导致重复测量） */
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
        structureDirty = true
        keepRowsBefore = 0
        updatedRanges.clear()
        offsetsDirty = true
    }

    /** position 之前的行结构和行高不受影响，之后的行需要重建 */
    private fun invalidateFrom(position: Int) {
        structureDirty = true
        keepRowsBefore = minOf(keepRowsBefore, position)
        offsetsDirty = true
    }

    override fun onAdapterChanged(
        oldAdapter: RecyclerView.Adapter<*>?, newAdapter: RecyclerView.Adapter<*>?
    ) {
        invalidateAll()
        observe(newAdapter)
    }

    override fun onItemsChanged(recyclerView: RecyclerView) = Unit

    override fun onItemsAdded(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) =
        invalidateFrom(positionStart)

    override fun onItemsRemoved(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) =
        invalidateFrom(positionStart)

    override fun onItemsMoved(recyclerView: RecyclerView, from: Int, to: Int, itemCount: Int) =
        invalidateFrom(minOf(from, to))

    override fun onItemsUpdated(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) {
        // span 大小可能随内容变化，所以也要重建行结构；结构没变的行保留行高，只重测被更新的行
        structureDirty = true
        updatedRanges.add(positionStart until positionStart + itemCount)
        offsetsDirty = true
    }

    /** 按 spanSizeLookup 重新分行，尽量保留未受影响的行高 */
    private fun ensureRows(n: Int) {
        if (!structureDirty && rowStart[rowStart.size - 1] == n) return

        val starts = ArrayList<Int>()
        if (n > 0) {
            starts.add(0)
            var used = 0
            for (p in 0 until n) {
                val s = spanSizeOf(p)
                if (used + s > spanCount) {
                    starts.add(p); used = 0
                }
                used += s
            }
        }
        starts.add(n)
        val newStart = starts.toIntArray()
        val newRows = newStart.size - 1
        val newHeights = IntArray(newRows) { -1 }

        // 从第 0 行开始，边界完全相同且在失效位置之前的行，保留行高
        for (r in 0 until minOf(newRows, rows)) {
            if (newStart[r] != rowStart[r] || newStart[r + 1] != rowStart[r + 1]) break
            if (newStart[r + 1] > keepRowsBefore) break
            newHeights[r] = rowHeights[r]
        }
        // 被 notifyItemChanged 的 item 所在行重测
        for (range in updatedRanges) {
            for (p in range) {
                if (p !in 0 until n) continue
                newHeights[rowOf(newStart, newRows, p)] = -1
            }
        }

        rowStart = newStart
        rowHeights = newHeights
        structureDirty = false
        keepRowsBefore = Int.MAX_VALUE
        updatedRanges.clear()
        offsetsDirty = true
    }

    private fun spanSizeOf(position: Int) = spanSizeLookup.getSpanSize(position).coerceIn(1, spanCount)

    /** 包含 position 的行号 */
    private fun rowOf(starts: IntArray, rowCount: Int, position: Int): Int {
        var lo = 0
        var hi = rowCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= position) lo = mid else hi = mid - 1
        }
        return lo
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
        ensureRows(n)

        if (isEnteringFromTop()) {                                // 从上方进入：整组测量
            measureRowsPrefix(recycler, w, untilRow = rows - 1, extraY = 0)
        } else {
            val untilRow = if (pendingExactUpTo >= 0 && n > 0) {
                rowOf(rowStart, rows, pendingExactUpTo.coerceAtMost(n - 1))
            } else -1
            measureRowsPrefix(recycler, w, untilRow, screenSpan())
        }

        ensureOffsets()
        val desired = rowOffsets[rows] + paddingTop + paddingBottom
        setMeasuredDimension(w, RecyclerView.LayoutManager.chooseSize(heightSpec, desired, minimumHeight))
    }

    /** 从第 0 行开始测量未测量的行：至少测到 [untilRow]，之后再往下测 [extraY] 的距离 */
    private fun measureRowsPrefix(recycler: RecyclerView.Recycler, w: Int, untilRow: Int, extraY: Int) {
        var limitY = if (untilRow < 0) extraY else Int.MAX_VALUE
        var y = 0
        var r = 0
        while (r < rows) {
            if (r > untilRow && y >= limitY) break
            if (rowHeights[r] < 0) {
                rowHeights[r] = obtainAndMeasureRow(r, recycler, w)
                for (v in rowViews) recycler.recycleView(v)
                rowViews.clear()
                offsetsDirty = true
            }
            y += rowHeights[r]
            if (r == untilRow) limitY = y + extraY
            r++
        }
    }

    private fun computeBorders(totalWidth: Int) {
        if (borders.size != spanCount + 1) borders = IntArray(spanCount + 1)
        val space = totalWidth - paddingLeft - paddingRight
        for (i in 0..spanCount) borders[i] = paddingLeft + (i.toLong() * space / spanCount).toInt()
    }

    /** 取出第 r 行的所有 View 并测量（结果放在 [rowViews]），返回行高 */
    private fun obtainAndMeasureRow(r: Int, recycler: RecyclerView.Recycler, w: Int): Int {
        computeBorders(w)
        rowViews.clear()
        if (rowSpanIndex.size < spanCount) rowSpanIndex = IntArray(spanCount)
        var spanIndex = 0
        var rowH = 0
        for (p in rowStart[r] until rowStart[r + 1]) {
            val s = spanSizeOf(p)
            val v = recycler.getViewForPosition(p)
            val h = measureItem(v, borders[spanIndex + s] - borders[spanIndex], exactHeight = -1)
            rowH = maxOf(rowH, h)
            rowSpanIndex[rowViews.size] = spanIndex
            rowViews.add(v)
            spanIndex += s
        }
        return rowH
    }

    /** 测量 item，返回含 margin + decoration 的高度；exactHeight >= 0 时按该高度精确测量 */
    private fun measureItem(child: View, cellWidth: Int, exactHeight: Int): Int {
        val lp = child.layoutParams as RecyclerView.LayoutParams
        calculateItemDecorationsForChild(child, tmpRect)
        val wUsed = lp.leftMargin + lp.rightMargin + tmpRect.left + tmpRect.right
        val hUsed = lp.topMargin + lp.bottomMargin + tmpRect.top + tmpRect.bottom
        val wSpec = RecyclerView.LayoutManager.getChildMeasureSpec(
            cellWidth, View.MeasureSpec.EXACTLY, wUsed, lp.width, false
        )
        val hSpec = if (exactHeight >= 0) {
            View.MeasureSpec.makeMeasureSpec(maxOf(0, exactHeight - hUsed), View.MeasureSpec.EXACTLY)
        } else {
            RecyclerView.LayoutManager.getChildMeasureSpec(
                0, View.MeasureSpec.UNSPECIFIED, hUsed, lp.height, true
            )
        }
        child.measure(wSpec, hSpec)
        return child.measuredHeight + hUsed
    }

    /** 未测量的行按已测行的平均行高估算 */
    private fun ensureOffsets() {
        if (!offsetsDirty && rowOffsets.size == rows + 1) return
        var sum = 0L
        var cnt = 0
        for (h in rowHeights) if (h >= 0) {
            sum += h; cnt++
        }
        val estimate = if (cnt > 0) (sum / cnt).toInt() else defaultEstimate()
        rowOffsets = IntArray(rows + 1)
        for (r in 0 until rows) {
            rowOffsets[r + 1] = rowOffsets[r] + if (rowHeights[r] >= 0) rowHeights[r] else estimate
        }
        offsetsDirty = false
    }

    private fun defaultEstimate(): Int = when {
        estimatedRowHeightPx > 0 -> estimatedRowHeightPx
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

    override fun scrollVerticallyBy(
        dy: Int, recycler: RecyclerView.Recycler, state: RecyclerView.State
    ): Int {
        if (syncing) {
            fill(recycler, state)
            syncs++
        }
        return 0
    }

    /** 从第 0 行往下，摆放与可视区相交的行；可视区及其上方遇到未测量的行当场测量 */
    private fun fill(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        val n = state.itemCount
        val w = width
        if (w != cacheWidth) {
            invalidateAll(); cacheWidth = w
        }
        ensureRows(n)
        if (n == 0) {
            removeAndRecycleAllViews(recycler)
            laidFirstRow = -1; laidLastRow = -1
            return
        }
        ensureOffsets()
        val oldTotal = rowOffsets[rows]
        computeBorders(w)

        detachAndScrapAttachedViews(recycler)
        val vp = viewport()
        var firstRow = -1
        var lastRow = -1
        var y = 0
        var r = 0
        while (r < rows && y < vp[1]) {
            val known = rowHeights[r]
            if (known >= 0 && y + known <= vp[0]) {        // 已测量且在可视区上方：跳过
                y += known; r++; continue
            }
            val rowH = obtainAndMeasureRow(r, recycler, w)
            if (rowH != rowHeights[r]) {
                rowHeights[r] = rowH; offsetsDirty = true
            }
            if (y + rowH <= vp[0]) {
                for (v in rowViews) recycler.recycleView(v)   // 测完发现在可视区上方
            } else {
                layoutRow(rowH, paddingTop + y)
                if (firstRow < 0) firstRow = r
                lastRow = r
            }
            rowViews.clear()
            y += rowH
            r++
        }
        for (vh in recycler.scrapList.toList()) recycler.recycleView(vh.itemView)

        laidFirstRow = firstRow; laidLastRow = lastRow
        ensureOffsets()
        if (rowOffsets[rows] != oldTotal) scheduleRemeasure()
    }

    /**
     * 摆放 [rowViews] 中已测量的一行：match_parent 高度的 item 拉伸到行高，其余顶部对齐。
     * RTL 时在内容区内左右镜像：第 0 列在最右边。
     */
    private fun layoutRow(rowH: Int, top: Int) {
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val mirror = paddingLeft + width - paddingRight      // 镜像：x' = mirror - x
        for (k in rowViews.indices) {
            val v = rowViews[k]
            val lp = v.layoutParams as RecyclerView.LayoutParams
            if (lp.height == ViewGroup.LayoutParams.MATCH_PARENT) {
                val cellWidth = getDecoratedMeasuredWidth(v) + lp.leftMargin + lp.rightMargin
                measureItem(v, cellWidth, exactHeight = rowH)
            }
            addView(v)
            val w = getDecoratedMeasuredWidth(v) + lp.leftMargin + lp.rightMargin
            val ltrLeft = borders[rowSpanIndex[k]]
            val left = if (rtl) mirror - (ltrLeft + w) else ltrLeft
            val bottom = top + getDecoratedMeasuredHeight(v) + lp.topMargin + lp.bottomMargin
            layoutDecoratedWithMargins(v, left, top, left + w, bottom)
        }
    }

    private fun scheduleRemeasure() {
        if (remeasurePosted) return
        remeasurePosted = true
        postOnAnimation {
            remeasurePosted = false
            requestLayout()
        }
    }

    // ---------------- 可视区（与线性版本相同） ----------------

    private class Location(val outer: RecyclerView, val itemView: View, val offset: Float)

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

    private fun screenSpan(): Int {
        val h = outerHeight(locate())
        return h + extraSpace(h)
    }

    private fun viewport(): IntArray {
        val loc = locate() ?: return intArrayOf(Int.MIN_VALUE / 2, Int.MAX_VALUE / 2)
        val h = outerHeight(loc)
        val extra = extraSpace(h)
        return intArrayOf(
            (-loc.offset).toInt() - paddingTop - extra,
            (h - loc.offset).toInt() - paddingTop + extra
        )
    }

    private fun isEnteringFromTop(): Boolean {
        if (!freshlyAttached) return false
        val loc = locate() ?: return false
        return loc.outer.childCount > 1 && loc.outer.indexOfChild(loc.itemView) == 0
    }

    /** 满足 rowOffsets[r+1] > y 的最小 r */
    private fun firstRowAt(y: Int): Int {
        var lo = 0
        var hi = rows
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (rowOffsets[mid + 1] > y) hi = mid else lo = mid + 1
        }
        return lo
    }

    /** 满足 rowOffsets[r] < y 的最大 r */
    private fun lastRowAt(y: Int): Int {
        var lo = -1
        var hi = rows - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (rowOffsets[mid] < y) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun needsFill(): Boolean {
        if (structureDirty) return false            // 数据变了，等正常的布局流程处理
        if (rows == 0) return laidFirstRow >= 0
        ensureOffsets()
        val vp = viewport()
        var f = firstRowAt(vp[0])
        var l = lastRowAt(vp[1])
        if (f > l) {
            f = -1; l = -1
        }
        return f != laidFirstRow || l != laidLastRow
    }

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
        if (rows == 0) return paddingTop
        ensureOffsets()
        val r = rowOf(rowStart, rows, position.coerceIn(0, rowStart[rows] - 1))
        return paddingTop + rowOffsets[r]
    }
}
