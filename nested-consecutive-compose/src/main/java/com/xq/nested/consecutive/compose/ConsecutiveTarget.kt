package com.xq.nested.consecutive.compose

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState

/**
 * 容器与一个可滚动子组件之间的适配层。
 *
 * 和 View 版一样只用精确信息：
 * - 能不能滚：canScrollForward / canScrollBackward；
 * - 滚了多少：dispatchRawDelta 的返回值（真实消费量）。
 * “滚到开头 / 末尾”按类型用最便宜的方式：懒加载列表用 requestScrollToItem（不会逐项组合中间的 item）。
 */
internal sealed class ConsecutiveTarget(val state: ScrollableState) {

    fun canScroll(direction: Int): Boolean =
        if (direction > 0) state.canScrollForward else state.canScrollBackward

    /** 滚动 delta（> 0 向内容末尾），返回实际消费的距离 */
    fun scrollBy(delta: Float): Float = state.dispatchRawDelta(delta)

    abstract fun scrollToStart()
    abstract fun scrollToEnd()

    private class Lazy(private val s: LazyListState) : ConsecutiveTarget(s) {
        override fun scrollToStart() = s.requestScrollToItem(0, 0)
        override fun scrollToEnd() {
            val n = s.layoutInfo.totalItemsCount
            if (n > 0) s.requestScrollToItem(n - 1, END_OFFSET)
        }
    }

    private class Grid(private val s: LazyGridState) : ConsecutiveTarget(s) {
        override fun scrollToStart() = s.requestScrollToItem(0, 0)
        override fun scrollToEnd() {
            val n = s.layoutInfo.totalItemsCount
            if (n > 0) s.requestScrollToItem(n - 1, END_OFFSET)
        }
    }

    private class Staggered(private val s: LazyStaggeredGridState) : ConsecutiveTarget(s) {
        override fun scrollToStart() = s.requestScrollToItem(0, 0)
        override fun scrollToEnd() {
            val n = s.layoutInfo.totalItemsCount
            if (n > 0) s.requestScrollToItem(n - 1, END_OFFSET)
        }
    }

    private class Scroll(private val s: ScrollState) : ConsecutiveTarget(s) {
        override fun scrollToStart() {
            s.dispatchRawDelta(-s.value.toFloat())
        }

        override fun scrollToEnd() {
            s.dispatchRawDelta((s.maxValue - s.value).toFloat())
        }
    }

    /** 其他 ScrollableState：只能逐段滚动，代价较高，尽量用上面几种 */
    private class Generic(s: ScrollableState) : ConsecutiveTarget(s) {
        override fun scrollToStart() {
            repeat(MAX_GENERIC_STEPS) { if (state.dispatchRawDelta(-GENERIC_STEP) == 0f) return }
        }

        override fun scrollToEnd() {
            repeat(MAX_GENERIC_STEPS) { if (state.dispatchRawDelta(GENERIC_STEP) == 0f) return }
        }
    }

    companion object {
        /**
         * 把最后一项放到顶边之上很远处：LazyLayout 会自动消除末尾空白，结果正好停在末尾
         *（只给 index 时只会把最后一项对齐到顶部，不是末尾）
         */
        private const val END_OFFSET = 1_000_000
        private const val GENERIC_STEP = 100_000f
        private const val MAX_GENERIC_STEPS = 64

        fun of(state: ScrollableState): ConsecutiveTarget = when (state) {
            is LazyListState -> Lazy(state)
            is LazyGridState -> Grid(state)
            is LazyStaggeredGridState -> Staggered(state)
            is ScrollState -> Scroll(state)
            else -> Generic(state)
        }
    }
}
