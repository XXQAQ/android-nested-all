package com.xq.nested.consecutive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.AnimationUtils
import android.widget.EdgeEffect
import android.widget.OverScroller
import android.widget.ScrollView
import androidx.core.view.NestedScrollingChild3
import androidx.core.view.NestedScrollingChildHelper
import androidx.core.view.NestedScrollingParent3
import androidx.core.view.NestedScrollingParentHelper
import androidx.core.view.ViewCompat
import androidx.core.widget.EdgeEffectCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * 连贯滚动容器：直接子 View 像纵向 LinearLayout 一样排列，可滚动的子控件（RecyclerView、
 * NestedScrollView、内层 ConsecutiveLayout，或通过 layout_scrollChild / [ConsecutiveScrollChild] 指定的
 * 内部控件）高度不超过一屏。其他控件（包括 WebView、框架 ScrollView）按普通控件处理。
 * 容器负责在“滚动自身”和“滚动某个子控件”之间切换，让所有内容像一个整体一样连续滚动。支持吸顶。
 *
 * 与 ConsecutiveScrollerLayout 同样的模型，但规避了它的问题：
 *
 * 1. 不估算、不假设：切换点用几何位置（子控件顶部是否到达“钉住”位置）+ canScrollVertically（边界处精确），
 *    滚动量用子控件的真实消费量。内容永远与手指严格同步，交界处不会顿。
 * 2. 能自己处理触摸的子控件（RecyclerView、NestedScrollView）不拦截：拖动、ItemTouchHelper、按压效果
 *    都是它们原生的，容器通过嵌套滑动（NestedScrollingParent3）在它们滚动前后接力。
 * 3. 整条链只有一条惯性轨迹：无论从哪里松手，惯性都由容器用同一个 OverScroller 完成，按位置精确分配，
 *    跨越子控件时速度和减速曲线连续（不做“停掉再重新 fling”的交接）。RecyclerView 由 nestedScrollBy
 *    驱动，惯性期间照样有预取。
 * 4. 只用一个 VelocityTracker，坐标系统一。在判定为拖动之前不吞事件，子 View 能正常收到。
 * 5. 布局变化时以“当前钉住的子控件 / 第一个可见子控件”为锚点恢复位置，不依赖估算值。
 *
 * 约定：
 * - 坐标：scrollY 是容器自身的滚动位置；dy > 0 表示向内容末尾方向滚动。
 * - 可滚动子控件 i 的“钉住位置” pinY(i) = top - paddingTop - 吸顶高度：容器滚动到这里时，它正好占满可视区，
 *   只有在钉住时它的内部才会滚动。
 * - [scrollBy] 是整体滚动（会分配给子控件）；[scrollTo] 只移动容器自身。
 * - 子 View 的上下 margin 支持；不支持滚动条（内容总长度无法精确得到，宁可不显示也不显示估算值）。
 */
class ConsecutiveLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewGroup(context, attrs, defStyleAttr), NestedScrollingParent3, NestedScrollingChild3 {

    companion object {
        const val SCROLL_STATE_IDLE = 0
        const val SCROLL_STATE_DRAGGING = 1
        const val SCROLL_STATE_SETTLING = 2

        private const val INVALID_POINTER = -1
        private const val MAX_ROUTE_STEPS = 64
        private const val KEY_SUPER = "super"
        private const val KEY_SCROLL_Y = "scrollY"
    }

    interface OnScrollListener {
        /** 整体内容滚动了 dy（含容器自身和所有子控件），> 0 表示向末尾方向 */
        fun onScrolled(layout: ConsecutiveLayout, dy: Int) {}
        fun onScrollStateChanged(layout: ConsecutiveLayout, state: Int) {}
    }

    // ---------------- 基础 ----------------

    private val scroller = OverScroller(context)
    private val touchSlop: Int
    private val minFlingVelocity: Int
    private val maxFlingVelocity: Int
    private val parentHelper = NestedScrollingParentHelper(this)
    private val childHelper = NestedScrollingChildHelper(this)
    private val targets = HashMap<View, ScrollTarget?>()
    private val listeners = ArrayList<OnScrollListener>()

    var scrollState = SCROLL_STATE_IDLE
        private set

    private var contentBottom = 0
    private var laidOutOnce = false
    private var pendingRestoreScrollY = -1
    private var drawOrder = IntArray(0)

    // ---------------- 触摸 ----------------

    private var velocityTracker: VelocityTracker? = null
    private var isBeingDragged = false
    private var activePointerId = INVALID_POINTER
    private var lastMotionY = 0
    private var initialMotionX = 0f
    private var initialMotionY = 0f
    private var downOnSelfHandlingChild = false
    private var nestedYOffset = 0
    private val scrollOffset = IntArray(2)
    private val scrollConsumed = IntArray(2)
    private val parentConsumed = IntArray(2)

    // ---------------- 惯性 ----------------

    private var lastFlingY = 0
    private var smoothScrolling = false

    /**
     * 正在自己做 TYPE_NON_TOUCH 滚动、并与容器协调的直接子 View。
     * 子控件的惯性都由容器接管，正常情况下不会出现；只用于兜底（例如业务代码自己调用了子控件的 nestedScrollBy）
     */
    private var nonTouchChild: View? = null
    private var childFlingVelocity = 0f
    private var lastNestedFrameTime = 0L

    // ---------------- 边缘效果 ----------------

    private val edgeTop = EdgeEffect(context)
    private val edgeBottom = EdgeEffect(context)

    init {
        val vc = ViewConfiguration.get(context)
        touchSlop = vc.scaledTouchSlop
        minFlingVelocity = vc.scaledMinimumFlingVelocity
        maxFlingVelocity = vc.scaledMaximumFlingVelocity
        setWillNotDraw(false)
        isChildrenDrawingOrderEnabled = true
        isNestedScrollingEnabled = true
    }

    // =====================================================================
    // LayoutParams
    // =====================================================================

    class LayoutParams : MarginLayoutParams {
        /** 是否吸顶 */
        var isSticky = false

        /**
         * 子 View 是包裹布局时，它内部真正负责纵向滚动的控件 id（xml：app:layout_scrollChild）。
         * 优先级高于 [ConsecutiveScrollChild]。运行时修改后调用 [ConsecutiveLayout.invalidateScrollTargets]
         */
        var scrollChildId = View.NO_ID

        /** 上一次测量时使用的规格（布局阶段需要按同样规格重新测量时使用） */
        internal var lastWidthSpec = 0
        internal var lastHeightSpec = 0

        constructor(c: Context, attrs: AttributeSet?) : super(c, attrs) {
            val a = c.obtainStyledAttributes(attrs, R.styleable.ConsecutiveLayout_Layout)
            isSticky = a.getBoolean(R.styleable.ConsecutiveLayout_Layout_layout_isSticky, false)
            scrollChildId = a.getResourceId(R.styleable.ConsecutiveLayout_Layout_layout_scrollChild, View.NO_ID)
            a.recycle()
        }

        constructor(width: Int, height: Int) : super(width, height)
        constructor(source: ViewGroup.LayoutParams) : super(source)
        constructor(source: MarginLayoutParams) : super(source)
        constructor(source: LayoutParams) : super(source as MarginLayoutParams) {
            isSticky = source.isSticky
            scrollChildId = source.scrollChildId
        }
    }

    override fun generateLayoutParams(attrs: AttributeSet?): ViewGroup.LayoutParams = LayoutParams(context, attrs)

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams =
        LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(p: ViewGroup.LayoutParams): ViewGroup.LayoutParams = when (p) {
        is LayoutParams -> LayoutParams(p)
        is MarginLayoutParams -> LayoutParams(p)
        else -> LayoutParams(p)
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?) = p is LayoutParams

    private val View.lp: LayoutParams get() = layoutParams as LayoutParams

    // =====================================================================
    // 子控件
    // =====================================================================

    /** 新加入、还没布局过的子 View：第一次布局前要按位置归位（见 [onLayout]） */
    private val freshChildren = HashSet<View>()

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        freshChildren.add(child)
        drawOrder = IntArray(0)
        invalidatePinCache()
    }

    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        freshChildren.remove(child)
        targets.remove(child)?.dispose()
        drawOrder = IntArray(0)
        invalidatePinCache()
    }

    // ---------------- 钉住位置缓存：每次布局算一次，滚动时 O(可滚动子控件数) ----------------

    private var pinCacheValid = false
    private var scrollableIndices = IntArray(0)   // 参与连贯滚动的可滚动子控件下标
    private var scrollablePins = IntArray(0)      // 对应的钉住位置

    private fun invalidatePinCache() {
        pinCacheValid = false
    }

    private fun ensurePinCache() {
        if (pinCacheValid) return
        val idx = ArrayList<Int>()
        for (i in 0 until childCount) if (targetOf(getChildAt(i)) != null) idx.add(i)
        scrollableIndices = idx.toIntArray()
        scrollablePins = IntArray(scrollableIndices.size) { computePinY(scrollableIndices[it]) }
        pinCacheValid = true
    }

    /** 子 View 的滚动目标变了（例如 [ConsecutiveScrollChild] 换了内部 View）时调用 */
    fun invalidateScrollTargets() {
        targets.values.forEach { it?.dispose() }
        targets.clear()
        requestLayout()
    }

    /** 纵向可滚动子控件（全部参与连贯滚动）；普通控件、吸顶控件返回 null */
    private fun targetOf(child: View): ScrollTarget? {
        val lp = child.lp
        if (lp.isSticky || child.visibility == View.GONE) return null
        val t = if (targets.containsKey(child)) targets[child] else {
            ScrollTarget.create(child, lp.scrollChildId).also {
                // 指定了 scrollChild 但暂时还找不到（例如内部 View 稍后才添加）：不缓存，下次再找
                if (it != null || lp.scrollChildId == View.NO_ID) targets[child] = it
            }
        }
        return if (t != null && t.supportsVertical()) t else null
    }

    /** 子控件 index 钉住时，压在它上面的吸顶 View 高度（最近的前一个吸顶 View） */
    private fun stickyInsetFor(index: Int): Int {
        for (k in index - 1 downTo 0) {
            val c = getChildAt(k)
            if (c.visibility == View.GONE) continue
            if (c.lp.isSticky) return c.measuredHeight
        }
        return 0
    }

    /** 可滚动子控件的钉住位置：容器 scrollY 等于它时，子控件顶部正好贴在可视区顶部（吸顶 View 下方） */
    private fun computePinY(index: Int): Int = getChildAt(index).top - paddingTop - stickyInsetFor(index)

    private fun maxScrollY(): Int = max(0, contentBottom - height)

    // =====================================================================
    // 测量与布局
    // =====================================================================

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val viewport = if (heightMode == MeasureSpec.UNSPECIFIED) {
            resources.displayMetrics.heightPixels
        } else MeasureSpec.getSize(heightMeasureSpec)
        val avail = max(0, viewport - paddingTop - paddingBottom)

        var contentHeight = 0
        var maxWidth = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.lp
            val wSpec = getChildMeasureSpec(
                widthMeasureSpec, paddingLeft + paddingRight + lp.leftMargin + lp.rightMargin, lp.width
            )
            val vMargins = lp.topMargin + lp.bottomMargin
            val hSpec = if (targetOf(c) != null) {
                // 可滚动子控件：最高一屏（减去压在它上面的吸顶 View）
                val maxH = max(0, avail - stickyInsetFor(i) - vMargins)
                when {
                    lp.height == ViewGroup.LayoutParams.MATCH_PARENT -> MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.EXACTLY)
                    lp.height >= 0 -> MeasureSpec.makeMeasureSpec(min(lp.height, maxH), MeasureSpec.EXACTLY)
                    else -> MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)
                }
            } else {
                // 普通控件：可以比一屏高，由容器自身滚动展示
                when {
                    lp.height == ViewGroup.LayoutParams.MATCH_PARENT ->
                        MeasureSpec.makeMeasureSpec(max(0, avail - vMargins), MeasureSpec.EXACTLY)
                    lp.height >= 0 -> MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
                    else -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                }
            }
            c.measure(wSpec, hSpec)
            lp.lastWidthSpec = wSpec
            lp.lastHeightSpec = hSpec
            contentHeight += c.measuredHeight + vMargins
            maxWidth = max(maxWidth, c.measuredWidth + lp.leftMargin + lp.rightMargin)
        }
        setMeasuredDimension(
            resolveSize(maxWidth + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(contentHeight + paddingTop + paddingBottom, heightMeasureSpec)
        )
    }

    private class Anchor(val child: View, val pinned: Boolean, val offset: Int)

    /** 布局前记下锚点（用上一次布局的几何信息）：优先“正钉住的可滚动子控件”，否则是覆盖可视区顶部的子控件 */
    private fun captureAnchor(): Anchor? {
        if (!laidOutOnce) return null
        ensurePinCache()
        for (k in scrollableIndices.indices) {
            val c = getChildAt(scrollableIndices[k])
            if (c.height > 0 && scrollY == scrollablePins[k]) return Anchor(c, true, 0)
        }
        val visibleTop = scrollY + paddingTop
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (c.bottom > visibleTop) return Anchor(c, false, scrollY - c.top)
        }
        return null
    }

    /** 按测量结果计算每个子 View 的 top，同时更新 contentBottom */
    private fun computeTops(tops: IntArray) {
        var y = paddingTop
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) {
                tops[i] = y
                continue
            }
            val lp = c.lp
            y += lp.topMargin
            tops[i] = y
            y += c.measuredHeight + lp.bottomMargin
        }
        contentBottom = y + paddingBottom
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val anchor = captureAnchor()
        val n = childCount

        // 1. 先算出新位置（还不摆放）
        val tops = IntArray(n)
        computeTops(tops)
        fun newPinY(i: Int) = tops[i] - paddingTop - stickyInsetFor(i)

        // 2. 目标位置：恢复状态 / 锚点不动（内容变化不会让正在看的部分跳动）
        val restoring = pendingRestoreScrollY >= 0
        fun targetY() = when {
            restoring -> pendingRestoreScrollY
            anchor == null -> scrollY
            anchor.pinned -> newPinY(indexOfChild(anchor.child))
            else -> tops[indexOfChild(anchor.child)] + anchor.offset
        }.coerceIn(0, maxScrollY())
        var target = targetY()

        // 3. 新加入的可滚动子控件，在摆放之前按位置归位：还没滚到的在开头（视觉顶部），已经滚过的在末尾。
        //    wrap_content 的 RecyclerView 在测量阶段就已经布局过，之后 scrollToPosition 会被本次布局结束时的
        //    onLayoutCompleted 清掉而不生效。所以归位后按同样规格重新测量一次，让它在这一次布局里就应用，
        //    第一帧就是正确的（例如 reverseLayout 的列表）
        if (freshChildren.isNotEmpty()) {
            var remeasured = false
            for (i in 0 until n) {
                val c = getChildAt(i)
                if (!freshChildren.remove(c)) continue
                val st = targetOf(c) ?: continue
                val p = newPinY(i)
                if (p > target) driving { st.scrollToStart() } else if (p < target) driving { st.scrollToEnd() } else continue
                if (c.isLayoutRequested && c.lp.lastHeightSpec != 0) {
                    c.measure(c.lp.lastWidthSpec, c.lp.lastHeightSpec)
                    remeasured = true
                }
            }
            if (remeasured) {
                computeTops(tops)
                target = targetY()
            }
        }
        if (restoring) pendingRestoreScrollY = -1

        // 4. 摆放
        for (i in 0 until n) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val left = paddingLeft + c.lp.leftMargin
            c.layout(left, tops[i], left + c.measuredWidth, tops[i] + c.measuredHeight)
        }
        drawOrder = IntArray(0)
        invalidatePinCache()
        ensurePinCache()

        super.scrollTo(0, target)
        laidOutOnce = true
        updateSticky()
        // 容器尺寸变化时，屏幕外的子控件归位（子控件归位本身会触发布局，所以不在每次布局都做）；滚动停止时也会归位
        if (changed && scrollState == SCROLL_STATE_IDLE) {
            post { if (scrollState == SCROLL_STATE_IDLE) normalizeOffscreenChildren() }
        }
    }

    // =====================================================================
    // 吸顶
    // =====================================================================

    /** 吸顶 View 贴在可视区顶部，被下一个吸顶 View 顶上去 */
    private fun updateSticky() {
        var prev: View? = null
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE || !c.lp.isSticky) continue
            prev?.let { applySticky(it, c) }
            prev = c
        }
        prev?.let { applySticky(it, null) }
    }

    private fun applySticky(s: View, next: View?) {
        var stuckTop = scrollY + paddingTop
        if (next != null) stuckTop = min(stuckTop, next.top - s.height)
        s.translationY = max(0, stuckTop - s.top).toFloat()
    }

    /** 吸顶 View 最后绘制（盖在其他内容上），触摸分发也会优先命中它们 */
    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int {
        if (drawOrder.size != childCount) {
            val order = IntArray(childCount)
            var k = 0
            for (i in 0 until childCount) if (!getChildAt(i).lp.isSticky) order[k++] = i
            for (i in 0 until childCount) if (getChildAt(i).lp.isSticky) order[k++] = i
            drawOrder = order
        }
        return drawOrder[drawingPosition]
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        updateSticky()
    }

    // =====================================================================
    // 核心：精确地分配滚动距离
    // =====================================================================

    /** 当前钉住、且能往 dir 方向滚动的可滚动子控件 index；没有返回 -1 */
    private fun findPinnedScrollable(dir: Int): Int {
        ensurePinCache()
        val sy = scrollY
        for (k in scrollableIndices.indices) {
            if (scrollablePins[k] != sy) continue
            val i = scrollableIndices[k]
            if (targetOf(getChildAt(i))?.canScroll(dir) == true) return i
        }
        return -1
    }

    /** 沿 dir 方向，下一个需要停下来交给子控件滚动的位置；没有返回 null */
    private fun nextPinY(dir: Int): Int? {
        ensurePinCache()
        val sy = scrollY
        var best: Int? = null
        for (k in scrollableIndices.indices) {
            val p = scrollablePins[k]
            if (dir > 0 && p > sy && (best == null || p < best)) {
                if (targetOf(getChildAt(scrollableIndices[k]))?.canScroll(1) == true) best = p
            } else if (dir < 0 && p < sy && (best == null || p > best)) {
                if (targetOf(getChildAt(scrollableIndices[k]))?.canScroll(-1) == true) best = p
            }
        }
        return best
    }

    /**
     * 把 dy 分配给容器自身和各子控件，返回实际消费的距离。
     *
     * 规则：钉住的子控件能滚就先滚它（按真实消费量扣减）；否则容器自身滚动，但最多滚到下一个钉住位置。
     * [stopAt] 不为 null 时，轮到 stopAt 这个直接子 View 滚动就停下，把剩余的留给它自己（嵌套滑动的预滚动阶段）。
     */
    private fun scrollContent(dy: Int, stopAt: View? = null): Int {
        if (dy == 0) return 0
        var remaining = dy
        var steps = 0
        while (remaining != 0 && steps++ < MAX_ROUTE_STEPS) {
            val dir = remaining.sign
            val pinned = findPinnedScrollable(dir)
            if (pinned >= 0) {
                val child = getChildAt(pinned)
                if (child === stopAt) break
                val c = driveChild(targetOf(child)!!, remaining)
                if (c != 0) {
                    remaining -= c
                    continue
                }
                // 子控件这次没能滚动（例如正在等待布局），容器越过它继续
            }
            var target = scrollY + remaining
            target = if (dir > 0) min(target, maxScrollY()) else max(target, 0)
            nextPinY(dir)?.let { p -> target = if (dir > 0) min(target, p) else max(target, p) }
            val move = target - scrollY
            if (move == 0) break
            super.scrollTo(0, target)
            remaining -= move
        }
        val consumed = dy - remaining
        if (consumed != 0) dispatchOnScrolled(consumed)
        return consumed
    }

    /**
     * 容器正在驱动某个子控件滚动。RecyclerView 的 nestedScrollBy 会顺带向父布局发起一次嵌套滑动，
     * 这期间拒绝它（否则会重入 onNestedPreScroll，并让容器误以为子控件开始了自己的滚动）
     */
    private var drivingChild = false

    private fun driveChild(t: ScrollTarget, dy: Int): Int = driving { t.scrollByExact(dy) }

    /** 容器主动操作子控件（驱动滚动、归位）期间，拒绝子控件因此发起的嵌套滑动 */
    private inline fun <T> driving(block: () -> T): T {
        val was = drivingChild
        drivingChild = true
        try {
            return block()
        } finally {
            drivingChild = was
        }
    }

    private var normalizing = false

    /** 屏幕外的可滚动子控件归位：上方的滚到末尾、下方的滚到开头，保证再次滚入时内容是连续的 */
    private fun normalizeOffscreenChildren() {
        if (normalizing) return                 // 防重入：归位过程中的任何状态变化都不会再次触发归位
        normalizing = true
        val wasDriving = drivingChild
        drivingChild = true                     // 归位期间子控件发起的嵌套滑动一律拒绝
        try {
            ensurePinCache()
            val visibleTop = scrollY + paddingTop
            val visibleBottom = scrollY + height - paddingBottom
            for (i in scrollableIndices) {
                val c = getChildAt(i)
                val t = targetOf(c) ?: continue
                if (c.bottom <= visibleTop) {
                    if (t.canScroll(1)) t.scrollToEnd()
                } else if (c.top >= visibleBottom) {
                    if (t.canScroll(-1)) t.scrollToStart()
                }
            }
        } finally {
            drivingChild = wasDriving
            normalizing = false
        }
    }

    // =====================================================================
    // 对外 API
    // =====================================================================

    fun addOnScrollListener(l: OnScrollListener) {
        listeners.add(l)
    }

    fun removeOnScrollListener(l: OnScrollListener) {
        listeners.remove(l)
    }

    private fun dispatchOnScrolled(dy: Int) {
        for (i in listeners.indices.reversed()) listeners[i].onScrolled(this, dy)
    }

    private fun setScrollState(state: Int) {
        if (state == scrollState) return
        scrollState = state
        for (i in listeners.indices.reversed()) listeners[i].onScrollStateChanged(this, state)
        if (state == SCROLL_STATE_IDLE) normalizeOffscreenChildren()
    }

    private fun updateIdleState() {
        if (!isBeingDragged && scroller.isFinished && nonTouchChild == null &&
            (parentHelper.nestedScrollAxes and ViewCompat.SCROLL_AXIS_VERTICAL) == 0
        ) setScrollState(SCROLL_STATE_IDLE)
    }

    /** 整体滚动 dy（分配给容器和子控件） */
    override fun scrollBy(x: Int, y: Int) {
        scrollContent(y)
    }

    /** 整体滚动 dy，返回实际滚动的距离（到头时小于 dy） */
    fun scrollContentBy(dy: Int): Int = scrollContent(dy)

    /** 只移动容器自身（会被限制在合法范围内） */
    override fun scrollTo(x: Int, y: Int) {
        super.scrollTo(0, y.coerceIn(0, maxScrollY()))
    }

    /** 整体平滑滚动 dy */
    fun smoothScrollBy(dy: Int, durationMs: Int = 250) {
        stopScroll()
        smoothScrolling = true
        lastFlingY = 0
        scroller.startScroll(0, 0, 0, dy, durationMs)
        startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL, ViewCompat.TYPE_NON_TOUCH)
        setScrollState(SCROLL_STATE_SETTLING)
        postInvalidateOnAnimation()
    }

    /** 直接定位到某个子 View：它的顶部贴到可视区顶部（吸顶 View 下方）再往下 offset */
    fun scrollToChild(child: View, offset: Int = 0) {
        val i = indexOfChild(child)
        require(i >= 0) { "not a direct child" }
        stopScroll()
        // 跳转后内容要连续：它前面的可滚动子控件都在末尾，它和它后面的都在开头。
        // 不能只处理目标自己：例如从列表中间跳回头部时，列表仍在屏幕上（不会被归位），它内部的偏移必须清掉
        ensurePinCache()
        driving {
            for (j in scrollableIndices) {
                val t = targetOf(getChildAt(j)) ?: continue
                if (j < i) {
                    if (t.canScroll(1)) t.scrollToEnd()
                } else if (t.canScroll(-1)) t.scrollToStart()
            }
            targetOf(child)?.let { t -> if (i !in scrollableIndices) t.scrollToStart() }
        }
        super.scrollTo(0, (child.top - paddingTop - stickyInsetFor(i) - offset).coerceIn(0, maxScrollY()))
        post { if (scrollState == SCROLL_STATE_IDLE) normalizeOffscreenChildren() }
    }

    /** 停止容器和子控件的惯性滚动 */
    fun stopScroll() {
        if (!scroller.isFinished) {
            scroller.abortAnimation()
            if (nonTouchChild == null) stopNestedScroll(ViewCompat.TYPE_NON_TOUCH)
        }
        smoothScrolling = false
        nonTouchChild?.let { stopChild(it) }
        updateIdleState()
    }

    /** 停止子控件的惯性。期间忽略它发起的嵌套滑动（NestedScrollView 用“按下 + 取消”来停止，会触发嵌套回调） */
    private var stoppingChildren = false

    private fun stopChild(child: View) {
        val t = targetOf(child) ?: return
        stoppingChildren = true
        try {
            t.stopScroll()
        } finally {
            stoppingChildren = false
        }
        // RecyclerView.stopScroll 会正常回调 onStopNestedScroll；NestedScrollView 的情况在这里兜底
        if (nonTouchChild === child) {
            parentHelper.onStopNestedScroll(t.view, ViewCompat.TYPE_NON_TOUCH)
            nonTouchChild = null
        }
    }

    fun isScrollTop() = !canScrollVertically(-1)
    fun isScrollBottom() = !canScrollVertically(1)

    /** 精确：容器自身或“还能滚到的”子控件能往该方向滚 */
    override fun canScrollVertically(direction: Int): Boolean {
        val sy = scrollY
        if (direction > 0 && sy < maxScrollY()) return true
        if (direction < 0 && sy > 0) return true
        ensurePinCache()
        for (k in scrollableIndices.indices) {
            val p = scrollablePins[k]
            val t = targetOf(getChildAt(scrollableIndices[k])) ?: continue
            if (direction > 0 && p >= sy && t.canScroll(1)) return true
            if (direction < 0 && p <= sy && t.canScroll(-1)) return true
        }
        return false
    }

    override fun shouldDelayChildPressedState() = true

    // ---------------- 焦点 / 无障碍 ----------------

    /**
     * 普通子控件里的某个区域需要显示出来（例如输入框获得焦点、弹出键盘）：整体滚动到可见。
     * 可滚动子控件内部的请求由它自己处理。
     */
    override fun requestChildRectangleOnScreen(child: View, rectangle: Rect, immediate: Boolean): Boolean {
        if (child.parent !== this || targetOf(child) != null) return false
        val visibleTop = scrollY + paddingTop + stuckStickyHeight()
        val visibleBottom = scrollY + height - paddingBottom
        val top = child.top + rectangle.top
        val bottom = child.top + rectangle.bottom
        val delta = when {
            bottom > visibleBottom && top > visibleTop -> min(bottom - visibleBottom, top - visibleTop)
            top < visibleTop && bottom < visibleBottom -> max(top - visibleTop, bottom - visibleBottom)
            else -> 0
        }
        if (delta == 0) return false
        if (immediate) scrollContent(delta) else smoothScrollBy(delta)
        return true
    }

    /** 当前贴在顶部的吸顶 View 的高度 */
    private fun stuckStickyHeight(): Int {
        val stuckTop = scrollY + paddingTop
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE || !c.lp.isSticky) continue
            if (c.top + c.translationY.toInt() == stuckTop && c.translationY > 0f) return c.height
        }
        return 0
    }

    override fun getAccessibilityClassName(): CharSequence = ScrollView::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (!isEnabled) return
        val up = canScrollVertically(-1)
        val down = canScrollVertically(1)
        info.isScrollable = up || down
        if (up) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
        }
        if (down) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (super.performAccessibilityAction(action, arguments)) return true
        if (!isEnabled) return false
        val page = height - paddingTop - paddingBottom
        val dir = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, android.R.id.accessibilityActionScrollDown -> 1
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, android.R.id.accessibilityActionScrollUp -> -1
            else -> return false
        }
        if (!canScrollVertically(dir)) return false
        smoothScrollBy(dir * page)
        return true
    }

    // =====================================================================
    // 触摸：只接管“不能自己处理触摸”的区域
    // =====================================================================

    /** 按下位置命中的直接子 View（吸顶的优先） */
    private fun childUnder(x: Float, y: Float): View? {
        val count = childCount
        for (k in count - 1 downTo 0) {
            val c = getChildAt(getChildDrawingOrder(count, k))
            if (c.visibility != View.VISIBLE) continue
            val top = c.top + c.translationY - scrollY
            val bottom = c.bottom + c.translationY - scrollY
            if (x >= c.left && x < c.right && y >= top && y < bottom) return c
        }
        return null
    }

    /**
     * 按下的子控件能自己处理拖动、并通过嵌套滑动和容器协调（RecyclerView、NestedScrollView、内层容器）：容器不拦截。
     * 其余（普通控件、吸顶标题、关闭了嵌套滑动的列表）由容器判定纵向拖动并接管。
     */
    private fun isSelfHandling(c: View?, x: Float, y: Float): Boolean =
        targetUnderTouch(c, x, y)?.handlesOwnTouch == true

    private val tmpRect = Rect()

    /**
     * 按下位置所在的滚动目标。滚动目标是包裹布局内部的控件（layout_scrollChild / ConsecutiveScrollChild）时，
     * 只有按在这个控件的范围内才算；按在包裹布局的其他部分（例如标题）上，按普通控件处理，由容器接管
     */
    private fun targetUnderTouch(c: View?, x: Float, y: Float): ScrollTarget? {
        if (c == null || c.lp.isSticky) return null
        val t = targetOf(c) ?: return null
        if (t.view === c) return t
        if (!t.view.isShown) return null
        tmpRect.set(0, 0, t.view.width, t.view.height)
        offsetDescendantRectToMyCoords(t.view, tmpRect)    // 容器内容坐标
        tmpRect.offset(0, -scrollY)                          // 转成触摸事件坐标
        return if (tmpRect.contains(x.toInt(), y.toInt())) t else null
    }

    private fun isFlinging() = !scroller.isFinished || nonTouchChild != null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_MOVE && isBeingDragged) return true
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                nestedYOffset = 0
                lastMotionY = ev.y.toInt()
                initialMotionX = ev.x
                initialMotionY = ev.y
                activePointerId = ev.getPointerId(0)
                initOrResetVelocityTracker()
                velocityTracker!!.addMovement(ev)
                val hit = childUnder(ev.x, ev.y)
                downOnSelfHandlingChild = isSelfHandling(hit, ev.x, ev.y)
                val ownFling = !scroller.isFinished
                val flingingChild = nonTouchChild
                stopScroll()
                // 惯性滚动中按下：停下并拦截，这次点击不会触发子 View（与 RecyclerView / NestedScrollView 一致）。
                // 唯一的例外是按在“正在自己 fling 的子控件”上：它会自己停下并吃掉这次点击，交给它处理
                isBeingDragged = ownFling || (flingingChild != null && flingingChild !== hit)
                if (isBeingDragged) setScrollState(SCROLL_STATE_DRAGGING)
                startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL, ViewCompat.TYPE_TOUCH)
            }

            MotionEvent.ACTION_MOVE -> {
                if (downOnSelfHandlingChild) return false
                if ((parentHelper.nestedScrollAxes and ViewCompat.SCROLL_AXIS_VERTICAL) != 0) return false
                val idx = ev.findPointerIndex(activePointerId)
                if (idx < 0) return false
                val y = ev.getY(idx)
                val yDiff = abs(y - initialMotionY)
                val xDiff = abs(ev.getX(idx) - initialMotionX)
                if (yDiff > touchSlop && yDiff > xDiff) {
                    isBeingDragged = true
                    // 拖动起点取“按下点 ± touchSlop”，并且这一帧就滚动（拦截的这个事件不会再送到 onTouchEvent）：
                    // 内容从第一帧起就严格等于“手指位移 - slop”，与 onTouchEvent 路径一致
                    lastMotionY = (if (y < initialMotionY) initialMotionY - touchSlop else initialMotionY + touchSlop).toInt()
                    velocityTracker?.addMovement(ev)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    setScrollState(SCROLL_STATE_DRAGGING)
                    dragTo(y.toInt(), ev.getX(idx))
                }
            }

            MotionEvent.ACTION_POINTER_UP -> onSecondaryPointerUp(ev)

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isBeingDragged = false
                        activePointerId = INVALID_POINTER
                recycleVelocityTracker()
                stopNestedScroll(ViewCompat.TYPE_TOUCH)
                updateIdleState()
            }
        }
        return isBeingDragged
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) nestedYOffset = 0
        val vtev = MotionEvent.obtain(ev)
        vtev.offsetLocation(0f, nestedYOffset.toFloat())

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (childCount == 0) {
                    vtev.recycle()
                    return false
                }
                if (isFlinging()) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    stopScroll()
                    isBeingDragged = true
                    setScrollState(SCROLL_STATE_DRAGGING)
                }
                lastMotionY = ev.y.toInt()
                initialMotionX = ev.x
                initialMotionY = ev.y
                activePointerId = ev.getPointerId(0)
                startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL, ViewCompat.TYPE_TOUCH)
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(activePointerId)
                if (idx >= 0) {
                    val y = ev.getY(idx).toInt()
                    var deltaY = lastMotionY - y
                    if (!isBeingDragged && abs(deltaY) > touchSlop) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        isBeingDragged = true
                        setScrollState(SCROLL_STATE_DRAGGING)
                        deltaY = if (deltaY > 0) deltaY - touchSlop else deltaY + touchSlop
                    }
                    if (isBeingDragged) {
                        lastMotionY = y + deltaY       // 起步时扣除 slop 后的等效起点
                        dragTo(y, ev.getX(idx))
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                val vt = velocityTracker!!
                vt.addMovement(vtev)
                vt.computeCurrentVelocity(1000, maxFlingVelocity.toFloat())
                val velocity = -vt.getYVelocity(activePointerId).toInt()
                if (isBeingDragged && abs(velocity) >= minFlingVelocity) {
                    if (!dispatchNestedPreFling(0f, velocity.toFloat())) {
                        dispatchNestedFling(0f, velocity.toFloat(), true)
                        fling(velocity)
                    }
                }
                endDrag()
            }

            MotionEvent.ACTION_CANCEL -> endDrag()

            MotionEvent.ACTION_POINTER_DOWN -> {
                val i = ev.actionIndex
                lastMotionY = ev.getY(i).toInt()
                activePointerId = ev.getPointerId(i)
            }

            MotionEvent.ACTION_POINTER_UP -> {
                onSecondaryPointerUp(ev)
                val i = ev.findPointerIndex(activePointerId)
                if (i >= 0) lastMotionY = ev.getY(i).toInt()
            }
        }
        velocityTracker?.addMovement(vtev)
        vtev.recycle()
        return true
    }

    /** 容器处理的拖动：手指移动到 y，按 lastMotionY 计算位移并分配（外层父布局 → 容器与子控件 → 外层父布局 → 边缘效果） */
    private fun dragTo(y: Int, x: Float) {
        var deltaY = lastMotionY - y
        deltaY -= releaseEdges(deltaY, x)
        scrollConsumed[0] = 0; scrollConsumed[1] = 0
        scrollOffset[0] = 0; scrollOffset[1] = 0
        if (dispatchNestedPreScroll(0, deltaY, scrollConsumed, scrollOffset, ViewCompat.TYPE_TOUCH)) {
            deltaY -= scrollConsumed[1]
            nestedYOffset += scrollOffset[1]
        }
        lastMotionY = y - scrollOffset[1]
        val consumed = scrollContent(deltaY)
        var unconsumed = deltaY - consumed
        scrollConsumed[0] = 0; scrollConsumed[1] = 0
        scrollOffset[0] = 0; scrollOffset[1] = 0
        dispatchNestedScroll(0, consumed, 0, unconsumed, scrollOffset, ViewCompat.TYPE_TOUCH, scrollConsumed)
        lastMotionY -= scrollOffset[1]
        nestedYOffset += scrollOffset[1]
        unconsumed -= scrollConsumed[1]
        if (unconsumed != 0) pullEdge(unconsumed, x)
    }

    private fun onSecondaryPointerUp(ev: MotionEvent) {
        val pointerIndex = ev.actionIndex
        if (ev.getPointerId(pointerIndex) == activePointerId) {
            val newIndex = if (pointerIndex == 0) 1 else 0
            lastMotionY = ev.getY(newIndex).toInt()
            activePointerId = ev.getPointerId(newIndex)
            velocityTracker?.clear()
        }
    }

    private fun endDrag() {
        isBeingDragged = false
        activePointerId = INVALID_POINTER
        recycleVelocityTracker()
        stopNestedScroll(ViewCompat.TYPE_TOUCH)
        edgeTop.onRelease()
        edgeBottom.onRelease()
        if (scrollState == SCROLL_STATE_DRAGGING) {
            if (isFlinging()) setScrollState(SCROLL_STATE_SETTLING) else updateIdleState()
        }
    }

    private fun initOrResetVelocityTracker() {
        velocityTracker?.clear() ?: run { velocityTracker = VelocityTracker.obtain() }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    // =====================================================================
    // 惯性滚动
    // =====================================================================

    /** 整体惯性滚动，velocityY > 0 表示向末尾方向 */
    fun fling(velocityY: Int) {
        if (abs(velocityY) < minFlingVelocity) return
        @Suppress("NAME_SHADOWING")
        val velocityY = velocityY.coerceIn(-maxFlingVelocity, maxFlingVelocity)   // 与 RecyclerView 一致
        scroller.forceFinished(true)
        smoothScrolling = false
        lastFlingY = 0
        scroller.fling(0, 0, 0, velocityY, 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
        startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL, ViewCompat.TYPE_NON_TOUCH)
        setScrollState(SCROLL_STATE_SETTLING)
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.isFinished) return
        if (!scroller.computeScrollOffset()) {
            finishOwnFling()
            return
        }
        val y = scroller.currY
        var dy = y - lastFlingY
        lastFlingY = y
        if (dy != 0) {
            scrollConsumed[0] = 0; scrollConsumed[1] = 0
            dispatchNestedPreScroll(0, dy, scrollConsumed, null, ViewCompat.TYPE_NON_TOUCH)
            dy -= scrollConsumed[1]
            val consumed = scrollContent(dy)
            var unconsumed = dy - consumed
            scrollConsumed[0] = 0; scrollConsumed[1] = 0
            dispatchNestedScroll(0, consumed, 0, unconsumed, null, ViewCompat.TYPE_NON_TOUCH, scrollConsumed)
            unconsumed -= scrollConsumed[1]
            if (unconsumed != 0) {
                absorbEdge(unconsumed, scroller.currVelocity.toInt())
                finishOwnFling()
                return
            }
        }
        // 整条链只用这一条惯性轨迹：跨越子控件时不交接、不重启，速度和减速曲线天然连续；
        // 列表由 nestedScrollBy 驱动，照样有预取
        if (scroller.isFinished) finishOwnFling() else postInvalidateOnAnimation()
    }

    private fun finishOwnFling() {
        scroller.abortAnimation()
        smoothScrolling = false
        if (nonTouchChild == null) stopNestedScroll(ViewCompat.TYPE_NON_TOUCH)
        updateIdleState()
    }

    // =====================================================================
    // 边缘效果（只用于容器自己处理的拖动；子控件自己处理时显示它们自己的）
    // =====================================================================

    private fun pullEdge(unconsumed: Int, x: Float) {
        if (overScrollMode == View.OVER_SCROLL_NEVER || height == 0) return
        if (unconsumed < 0) {
            EdgeEffectCompat.onPullDistance(edgeTop, -unconsumed.toFloat() / height, x / width)
            if (!edgeBottom.isFinished) edgeBottom.onRelease()
        } else {
            EdgeEffectCompat.onPullDistance(edgeBottom, unconsumed.toFloat() / height, 1f - x / width)
            if (!edgeTop.isFinished) edgeTop.onRelease()
        }
        postInvalidateOnAnimation()
    }

    /** 拉伸状态下反向拖动：先收回拉伸，返回收回所消费的距离 */
    private fun releaseEdges(deltaY: Int, x: Float): Int {
        if (height == 0) return 0
        var consumed = 0
        if (deltaY > 0 && EdgeEffectCompat.getDistance(edgeTop) != 0f) {
            val c = EdgeEffectCompat.onPullDistance(edgeTop, -deltaY.toFloat() / height, x / width)
            consumed = (-c * height).roundToInt()
            if (EdgeEffectCompat.getDistance(edgeTop) == 0f) edgeTop.onRelease()
        } else if (deltaY < 0 && EdgeEffectCompat.getDistance(edgeBottom) != 0f) {
            val c = EdgeEffectCompat.onPullDistance(edgeBottom, deltaY.toFloat() / height, 1f - x / width)
            consumed = (c * height).roundToInt()
            if (EdgeEffectCompat.getDistance(edgeBottom) == 0f) edgeBottom.onRelease()
        }
        if (consumed != 0) postInvalidateOnAnimation()
        return consumed
    }

    private fun absorbEdge(unconsumed: Int, velocity: Int) {
        if (overScrollMode == View.OVER_SCROLL_NEVER) return
        if (unconsumed < 0) edgeTop.onAbsorb(velocity) else edgeBottom.onAbsorb(velocity)
        postInvalidateOnAnimation()
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        if (overScrollMode == View.OVER_SCROLL_NEVER) return
        val w = width
        val h = height
        if (!edgeTop.isFinished) {
            val rc = canvas.save()
            canvas.translate(0f, scrollY.toFloat())
            edgeTop.setSize(w, h)
            if (edgeTop.draw(canvas)) postInvalidateOnAnimation()
            canvas.restoreToCount(rc)
        }
        if (!edgeBottom.isFinished) {
            val rc = canvas.save()
            canvas.translate(-w.toFloat(), (scrollY + h).toFloat())
            canvas.rotate(180f, w.toFloat(), 0f)
            edgeBottom.setSize(w, h)
            if (edgeBottom.draw(canvas)) postInvalidateOnAnimation()
            canvas.restoreToCount(rc)
        }
    }

    // =====================================================================
    // 嵌套滑动：作为父布局（子控件自己处理触摸 / 惯性时）
    // =====================================================================

    private fun directChildOf(target: View): View? {
        var v: View = target
        while (true) {
            val p = v.parent ?: return null
            if (p === this) return v
            v = p as? View ?: return null
        }
    }

    override fun onStartNestedScroll(child: View, target: View, axes: Int, type: Int) =
        !stoppingChildren && !drivingChild && (axes and ViewCompat.SCROLL_AXIS_VERTICAL) != 0

    override fun onNestedScrollAccepted(child: View, target: View, axes: Int, type: Int) {
        parentHelper.onNestedScrollAccepted(child, target, axes, type)
        startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL, type)
        if (type == ViewCompat.TYPE_NON_TOUCH) {
            // 子控件开始原生惯性滚动：接管容器自己的惯性（如果有）
            if (!scroller.isFinished) {
                scroller.abortAnimation()
                smoothScrolling = false
            }
            nonTouchChild = child
            childFlingVelocity = 0f
            lastNestedFrameTime = 0L
            absorbedThisFling = false
            setScrollState(SCROLL_STATE_SETTLING)
        } else {
            setScrollState(SCROLL_STATE_DRAGGING)
        }
    }

    override fun onStopNestedScroll(target: View, type: Int) {
        parentHelper.onStopNestedScroll(target, type)
        // 兜底：预滚动之后子控件没有再回调 onNestedScroll，把还没报告的部分补报给父布局
        if (nestedStepConsumed != 0) {
            dispatchNestedScroll(0, nestedStepConsumed, 0, 0, null, type)
            nestedStepConsumed = 0
        }
        stopNestedScroll(type)
        if (type == ViewCompat.TYPE_NON_TOUCH) nonTouchChild = null
        if (type == ViewCompat.TYPE_TOUCH) {
            if (!edgeTop.isFinished) edgeTop.onRelease()
            if (!edgeBottom.isFinished) edgeBottom.onRelease()
        }
        updateIdleState()
    }

    /** 子控件滚动之前：先让外层父布局处理，再收回拉伸效果，再把容器该滚的部分滚掉（直到轮到这个子控件自己滚） */
    override fun onNestedPreScroll(target: View, dx: Int, dy: Int, consumed: IntArray, type: Int) {
        parentConsumed[0] = 0; parentConsumed[1] = 0
        dispatchNestedPreScroll(dx, dy, parentConsumed, null, type)
        var rest = dy - parentConsumed[1]
        val released = if (type == ViewCompat.TYPE_TOUCH) releaseEdges(rest, width / 2f) else 0
        rest -= released
        val child = directChildOf(target)
        val t = if (child != null) targetOf(child) else null
        val mine = if (t != null && t.view === target) scrollContent(rest, stopAt = child) else 0
        consumed[1] += parentConsumed[1] + released + mine
        nestedStepConsumed += mine          // 这一步里容器内部发生的滚动，稍后在 onNestedScroll 里一起向上报告
        if (type == ViewCompat.TYPE_NON_TOUCH) trackChildFlingVelocity(dy)
    }

    /**
     * 一次嵌套滑动步骤（子控件的 预滚动 → 自己滚动 → 后滚动）里，本容器内部发生的全部滚动量。
     * 向父布局报告 dyConsumed 时必须包含它：如果本容器是嵌套在外层 ConsecutiveLayout 里的内层容器，
     * 外层要靠这个值统计“整体内容滚动了多少”，漏报会让外层的累计滚动量越来越偏
     */
    private var nestedStepConsumed = 0

    /** 本次惯性已经在容器边缘做过吸收效果 */
    private var absorbedThisFling = false

    /** 子控件滚动之后：它滚不动的部分由容器继续分配，再剩下的交给外层父布局，最后显示在容器边缘的越界效果 */
    override fun onNestedScroll(
        target: View, dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int,
        type: Int, consumed: IntArray,
    ) {
        if (dyConsumed != 0) dispatchOnScrolled(dyConsumed)    // 子控件自己滚动的部分也计入整体滚动
        val mine = scrollContent(dyUnconsumed)
        consumed[1] += mine
        val beforeParent = consumed[1]
        // 向上报告“本容器内部这一步一共滚了多少”：预滚动 + 子控件自己 + 后滚动
        val stepTotal = nestedStepConsumed + dyConsumed + mine
        nestedStepConsumed = 0
        dispatchNestedScroll(0, stepTotal, 0, dyUnconsumed - mine, null, type, consumed)
        val leftover = dyUnconsumed - mine - (consumed[1] - beforeParent)
        val child = directChildOf(target)

        // 整体已经到头：越界效果画在容器的边缘（而不是子控件自己的边缘，它可能在屏幕中间）
        if (leftover != 0 && overScrollMode != View.OVER_SCROLL_NEVER) {
            consumed[1] += leftover
            if (type == ViewCompat.TYPE_TOUCH) {
                pullEdge(leftover, width / 2f)
            } else if (!absorbedThisFling) {
                absorbedThisFling = true
                absorbEdge(leftover, abs(childFlingVelocity).toInt())
                if (child != null) post { if (nonTouchChild === child) stopChild(child) }
            }
        }
    }

    private val legacyConsumed = IntArray(2)

    override fun onNestedScroll(
        target: View, dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int, type: Int,
    ) {
        legacyConsumed[0] = 0; legacyConsumed[1] = 0
        onNestedScroll(target, dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed, type, legacyConsumed)
    }

    /**
     * 子控件（RecyclerView、NestedScrollView、内层 ConsecutiveLayout）松手要开始纵向惯性时，由容器接管：
     * 整页只有一种滚动——连贯滚动，所以任何纵向惯性都是整页的惯性。
     * 用同一个初速度、同一套物理参数，只跑一条惯性轨迹，按位置精确分配给容器自身和各个子控件。
     *
     * 如果让子控件自己 fling、滚到头再交接，每次交接都要用“当前速度”重新开始一次 fling。
     * Android 的惯性曲线不是无记忆的，重新开始会回到曲线开头那段较慢的减速，
     * 实测每次交接都让剩余惯性距离偏差约 5%～11%，交接越多越明显。
     * 列表仍然由 nestedScrollBy 驱动，惯性期间照样有预取。
     */
    override fun onNestedPreFling(target: View, velocityX: Float, velocityY: Float): Boolean {
        if (dispatchNestedPreFling(velocityX, velocityY)) return true
        if (abs(velocityY) < minFlingVelocity) return false       // 横向列表的惯性（纵向速度为 0）交给它自己
        dispatchNestedFling(velocityX, velocityY, true)
        fling(velocityY.toInt())
        return true
    }

    /** 不会通过 TYPE_NON_TOUCH 交回剩余距离的旧子控件（consumed=false）：由容器自己惯性滚动 */
    override fun onNestedFling(target: View, velocityX: Float, velocityY: Float, consumed: Boolean): Boolean {
        if (!consumed) {
            dispatchNestedFling(0f, velocityY, true)
            fling(velocityY.toInt())
            return true
        }
        return false
    }

    override fun getNestedScrollAxes() = parentHelper.nestedScrollAxes

    // NestedScrollingParent（v1）重载
    override fun onStartNestedScroll(child: View, target: View, nestedScrollAxes: Int) =
        onStartNestedScroll(child, target, nestedScrollAxes, ViewCompat.TYPE_TOUCH)

    override fun onNestedScrollAccepted(child: View, target: View, axes: Int) =
        onNestedScrollAccepted(child, target, axes, ViewCompat.TYPE_TOUCH)

    override fun onStopNestedScroll(target: View) = onStopNestedScroll(target, ViewCompat.TYPE_TOUCH)

    override fun onNestedScroll(target: View, dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int) =
        onNestedScroll(target, dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed, ViewCompat.TYPE_TOUCH)

    override fun onNestedPreScroll(target: View, dx: Int, dy: Int, consumed: IntArray) =
        onNestedPreScroll(target, dx, dy, consumed, ViewCompat.TYPE_TOUCH)

    /**
     * 估算“自己做 TYPE_NON_TOUCH 滚动的子控件”（兜底情况）当前的速度，
     * 只用于它滚到整体尽头时在容器边缘显示吸收效果
     */
    private fun trackChildFlingVelocity(frameDy: Int) {
        val now = AnimationUtils.currentAnimationTimeMillis()
        if (lastNestedFrameTime != 0L && now > lastNestedFrameTime) {
            childFlingVelocity = frameDy * 1000f / (now - lastNestedFrameTime)
        }
        lastNestedFrameTime = now
    }

    // =====================================================================
    // 嵌套滑动：作为子 View（例如放在 CoordinatorLayout / 下拉刷新里）
    // =====================================================================

    // View 的构造函数可能在 childHelper 初始化之前就调用这两个方法（xml 里写了 nestedScrollingEnabled）
    @Suppress("SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
    override fun setNestedScrollingEnabled(enabled: Boolean) {
        if (childHelper == null) return
        childHelper.isNestedScrollingEnabled = enabled
    }

    @Suppress("SENSELESS_COMPARISON")
    override fun isNestedScrollingEnabled() = childHelper != null && childHelper.isNestedScrollingEnabled

    override fun startNestedScroll(axes: Int) = startNestedScroll(axes, ViewCompat.TYPE_TOUCH)
    override fun startNestedScroll(axes: Int, type: Int) = childHelper.startNestedScroll(axes, type)
    override fun stopNestedScroll() = stopNestedScroll(ViewCompat.TYPE_TOUCH)
    override fun stopNestedScroll(type: Int) = childHelper.stopNestedScroll(type)
    override fun hasNestedScrollingParent() = hasNestedScrollingParent(ViewCompat.TYPE_TOUCH)
    override fun hasNestedScrollingParent(type: Int) = childHelper.hasNestedScrollingParent(type)

    override fun dispatchNestedScroll(
        dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int,
        offsetInWindow: IntArray?, type: Int, consumed: IntArray,
    ) = childHelper.dispatchNestedScroll(dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed, offsetInWindow, type, consumed)

    override fun dispatchNestedScroll(
        dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int, offsetInWindow: IntArray?, type: Int,
    ) = childHelper.dispatchNestedScroll(dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed, offsetInWindow, type)

    override fun dispatchNestedScroll(
        dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int, offsetInWindow: IntArray?,
    ) = childHelper.dispatchNestedScroll(dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed, offsetInWindow)

    override fun dispatchNestedPreScroll(dx: Int, dy: Int, consumed: IntArray?, offsetInWindow: IntArray?, type: Int) =
        childHelper.dispatchNestedPreScroll(dx, dy, consumed, offsetInWindow, type)

    override fun dispatchNestedPreScroll(dx: Int, dy: Int, consumed: IntArray?, offsetInWindow: IntArray?) =
        childHelper.dispatchNestedPreScroll(dx, dy, consumed, offsetInWindow)

    override fun dispatchNestedFling(velocityX: Float, velocityY: Float, consumed: Boolean) =
        childHelper.dispatchNestedFling(velocityX, velocityY, consumed)

    override fun dispatchNestedPreFling(velocityX: Float, velocityY: Float) =
        childHelper.dispatchNestedPreFling(velocityX, velocityY)

    // =====================================================================
    // 生命周期与状态
    // =====================================================================

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        scroller.abortAnimation()
        childHelper.onDetachedFromWindow()
    }

    /**
     * 自身或任何一层父布局变为不可见（例如 Fragment hide）：立即停止惯性和拖动。
     * 惯性是在绘制时推进的，不可见时不会绘制；如果不停止，惯性会停在半路、状态一直是“惯性中”，
     * 重新显示时 OverScroller 按时间计算，会一下子跳到惯性终点
     */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) stopWhenHidden()
    }

    /**
     * 兜底：onVisibilityAggregated 只在窗口可见时才会分发；
     * onVisibilityChanged 在自身或任何一层父布局的可见性变化时都会回调
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE || !isShown) stopWhenHidden()
    }

    private fun stopWhenHidden() {
        if (isBeingDragged) endDrag()
        stopScroll()
        if (!edgeTop.isFinished) edgeTop.finish()
        if (!edgeBottom.isFinished) edgeBottom.finish()
    }

    override fun onSaveInstanceState(): Parcelable = Bundle().apply {
        putParcelable(KEY_SUPER, super.onSaveInstanceState())
        putInt(KEY_SCROLL_Y, scrollY)
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        if (state is Bundle) {
            pendingRestoreScrollY = state.getInt(KEY_SCROLL_Y, -1)
            @Suppress("DEPRECATION")
            super.onRestoreInstanceState(state.getParcelable(KEY_SUPER))
            requestLayout()
        } else {
            super.onRestoreInstanceState(state)
        }
    }
}
