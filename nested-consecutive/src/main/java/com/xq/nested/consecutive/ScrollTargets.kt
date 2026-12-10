package com.xq.nested.consecutive

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager

/**
 * 让自定义 View 把纵向滚动交给它内部的某个 View（例如带标题的卡片里的 RecyclerView、
 * 根布局是 FrameLayout 的 Fragment 里的 RecyclerView）。
 */
interface ConsecutiveScrollChild {
    /** 实际负责纵向滚动的 View：自身或某个下级 View */
    fun getConsecutiveScrollTarget(): View
}

/**
 * 容器与一个“可滚动子控件”之间的适配层。
 *
 * 关键约定：所有方法都只使用精确信息——
 * - 能不能滚：[View.canScrollVertically]（布尔值，在边界处是精确的）；
 * - 滚了多少：真实消费量（滚动前后的差值 / RecyclerView 回调的 dy），从不假设“请求多少就滚了多少”；
 * - 不使用 computeVerticalScrollOffset 这类估算值来分配滑动距离。
 */
internal abstract class ScrollTarget(val view: View) {

    /** 当前是否是纵向可滚动的（例如 RecyclerView 的 LayoutManager 可能是横向的，或者还没设置） */
    abstract fun supportsVertical(): Boolean

    open fun canScroll(direction: Int): Boolean = view.canScrollVertically(direction)

    /** 滚动 dy，返回实际消费的距离 */
    abstract fun scrollByExact(dy: Int): Int

    abstract fun scrollToStart()
    abstract fun scrollToEnd()

    /** 停止子控件自己的惯性滚动 */
    abstract fun stopScroll()

    /**
     * 子控件是否自己处理拖动并通过嵌套滑动（NestedScrollingChild）与容器协调。
     * true：容器不拦截落在它上面的手势，拖动、ItemTouchHelper、按压效果都是它原生的；
     *       松手时的惯性由容器在 onNestedPreFling 里接管，整条链只用一条惯性轨迹。
     * false：子控件关闭了嵌套滑动（setNestedScrollingEnabled(false)），容器接管手势，用 [scrollByExact] 驱动它。
     */
    abstract val handlesOwnTouch: Boolean

    open fun dispose() {}

    companion object {
        /**
         * 找到子 View 对应的纵向滚动目标，没有则返回 null（普通控件）。
         * 优先级：layout_scrollChild 指定的内部控件 > ConsecutiveScrollChild 接口 > 子 View 自身
         */
        fun create(child: View, scrollChildId: Int = View.NO_ID): ScrollTarget? {
            val v = when {
                scrollChildId != View.NO_ID -> child.findViewById<View>(scrollChildId) ?: return null
                child is ConsecutiveScrollChild -> child.getConsecutiveScrollTarget()
                else -> child
            }
            // 只支持能通过嵌套滑动协调的控件；WebView、框架 ScrollView 等按普通控件处理
            return when (v) {
                is ConsecutiveLayout -> NestedConsecutiveTarget(v)
                is RecyclerView -> RecyclerViewTarget(v)
                is NestedScrollView -> NestedScrollViewTarget(v)
                else -> null
            }
        }

        /** 用一次“按下 + 取消”打断 NestedScrollView 的惯性（它没有公开的 stop 方法） */
        fun abortByTouch(view: View) {
            val t = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 0f, 0f, 0)
            view.dispatchTouchEvent(down)
            down.recycle()
            val cancel = MotionEvent.obtain(t, t, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            view.dispatchTouchEvent(cancel)
            cancel.recycle()
        }
    }
}

internal class RecyclerViewTarget(private val rv: RecyclerView) : ScrollTarget(rv) {

    private var tracking = false
    private var accumulated = 0

    /** RecyclerView 滚动不返回消费量，但会同步回调 onScrolled(实际 dx, 实际 dy) */
    private val listener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (tracking) accumulated += dy
        }
    }

    init {
        rv.addOnScrollListener(listener)
    }

    override fun supportsVertical() = rv.layoutManager?.canScrollVertically() == true

    /**
     * 用 nestedScrollBy 而不是 scrollBy：两者滚动逻辑相同，但 nestedScrollBy 会安排 RecyclerView 的预取
     * （GapWorker），容器驱动列表时（包括整条链的惯性）也不会因为临时创建 item 掉帧。
     * 它会顺带向父布局发起一次 TYPE_NON_TOUCH 嵌套滑动，容器在驱动期间会拒绝（见 ConsecutiveLayout.drivingChild）。
     */
    override fun scrollByExact(dy: Int): Int {
        if (dy == 0) return 0
        accumulated = 0
        tracking = true
        try {
            rv.nestedScrollBy(0, dy)
        } finally {
            tracking = false
        }
        return accumulated
    }

    private fun isReversed(): Boolean = when (val lm = rv.layoutManager) {
        is LinearLayoutManager -> lm.reverseLayout
        is StaggeredGridLayoutManager -> lm.reverseLayout
        else -> false
    }

    /** position 0 贴在布局起始边（正向 = 视觉顶部，reverseLayout = 视觉底部） */
    private fun alignFirstToLayoutStart() {
        when (val lm = rv.layoutManager) {
            is LinearLayoutManager -> lm.scrollToPositionWithOffset(0, 0)
            is StaggeredGridLayoutManager -> lm.scrollToPositionWithOffset(0, 0)
            else -> rv.scrollToPosition(0)
        }
    }

    /**
     * 视觉顶部。
     * - 正向：position 0 贴顶。
     * - reverseLayout：最后一项在视觉顶部。scrollToPosition 让它“可见”时，因为它在当前窗口上方，会对齐到顶边。
     */
    override fun scrollToStart() {
        rv.stopScroll()
        val n = rv.adapter?.itemCount ?: 0
        if (n == 0) return
        if (isReversed()) rv.scrollToPosition(n - 1) else alignFirstToLayoutStart()
    }

    /**
     * 视觉底部。
     * - 正向：把最后一项放到顶边之上很远处，LayoutManager 会自动消除底部空白，结果正好停在末尾
     *  （scrollToPosition 遇到比列表还高的最后一项时只会对齐它的顶部，不是末尾）。
     * - reverseLayout：position 0 贴在布局起始边，也就是视觉底部。
     */
    override fun scrollToEnd() {
        rv.stopScroll()
        val n = rv.adapter?.itemCount ?: 0
        if (n == 0) return
        if (isReversed()) {
            alignFirstToLayoutStart()
        } else when (val lm = rv.layoutManager) {
            is LinearLayoutManager -> lm.scrollToPositionWithOffset(n - 1, -1_000_000)
            is StaggeredGridLayoutManager -> lm.scrollToPositionWithOffset(n - 1, -1_000_000)
            else -> rv.scrollToPosition(n - 1)
        }
    }

    override fun stopScroll() = rv.stopScroll()

    override val handlesOwnTouch: Boolean get() = rv.isNestedScrollingEnabled

    override fun dispose() = rv.removeOnScrollListener(listener)
}

/**
 * 嵌套的 ConsecutiveLayout：它自己处理触摸和惯性，并通过嵌套滑动与外层协调，
 * 外层只需要在需要时精确地驱动它（[ConsecutiveLayout.scrollContentBy] 返回真实消费量）。
 */
internal class NestedConsecutiveTarget(private val inner: ConsecutiveLayout) : ScrollTarget(inner) {
    override fun supportsVertical() = true
    override fun canScroll(direction: Int) = inner.canScrollVertically(direction)
    override fun scrollByExact(dy: Int) = inner.scrollContentBy(dy)

    override fun scrollToStart() {
        inner.stopScroll()
        repeat(256) { if (inner.scrollContentBy(-1_000_000) == 0) return }
    }

    override fun scrollToEnd() {
        inner.stopScroll()
        repeat(256) { if (inner.scrollContentBy(1_000_000) == 0) return }
    }

    override fun stopScroll() = inner.stopScroll()

    override val handlesOwnTouch: Boolean get() = inner.isNestedScrollingEnabled
}

/** NestedScrollView：以 scrollY 表示滚动位置 */
internal class NestedScrollViewTarget(private val nsv: NestedScrollView) : ScrollTarget(nsv) {

    override fun supportsVertical() = true

    override fun scrollByExact(dy: Int): Int {
        if (dy == 0 || !nsv.canScrollVertically(if (dy > 0) 1 else -1)) return 0
        val before = nsv.scrollY
        nsv.scrollBy(0, dy)
        return nsv.scrollY - before
    }

    // 归位只发生在屏幕外的子控件上；连贯滚动的子控件不会自己惯性滚动（惯性由容器接管），所以不需要先停止。
    // 不能在这里调用 stopScroll：“按下 + 取消”会触发嵌套滑动和状态变化，而状态变为空闲又会触发归位，形成递归
    override fun scrollToStart() {
        nsv.scrollTo(nsv.scrollX, 0)
    }

    override fun scrollToEnd() {
        repeat(32) {
            if (!nsv.canScrollVertically(1)) return
            nsv.scrollBy(0, 1_000_000)
        }
    }

    override fun stopScroll() = abortByTouch(nsv)

    override val handlesOwnTouch: Boolean get() = nsv.isNestedScrollingEnabled
}
