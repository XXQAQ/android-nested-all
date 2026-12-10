package com.xq.nested.layoutmanager

import android.view.View
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 外层滚动到“第 outerPosition 组的第 innerPosition 项”。
 *
 * 1. 先把目标组滚到顶部，让它被 bind 出来；
 * 2. 要求内层把目标之前的项全部精确测量；
 * 3. 按精确偏移跳转。这样往上滚时目标组内不会跳；更上面的组会以“从上方进入”的方式整组测量。
 */
object NestedScrollHelper {

    fun scrollTo(
        outer: RecyclerView,
        outerPosition: Int,
        innerPosition: Int,
        /** 目标项距离外层顶部的距离 */
        offsetPx: Int = 0,
        /** 从外层 ViewHolder 里取出内层 RecyclerView */
        findInner: (RecyclerView.ViewHolder) -> RecyclerView?,
    ) {
        val outerLm = outer.layoutManager as? LinearLayoutManager ?: return
        outerLm.scrollToPositionWithOffset(outerPosition, 0)
        afterNextLayout(outer) {
            val vh = outer.findViewHolderForAdapterPosition(outerPosition) ?: return@afterNextLayout
            val inner = findInner(vh) ?: return@afterNextLayout
            val lm = inner.layoutManager
            if (lm is NestedViewportLayout) {
                lm.requireExactUpTo(innerPosition)
                afterNextLayout(outer) { finish(outer, outerLm, outerPosition, innerPosition, offsetPx, findInner) }
            } else {
                finish(outer, outerLm, outerPosition, innerPosition, offsetPx, findInner)
            }
        }
    }

    private fun finish(
        outer: RecyclerView,
        outerLm: LinearLayoutManager,
        outerPosition: Int,
        innerPosition: Int,
        offsetPx: Int,
        findInner: (RecyclerView.ViewHolder) -> RecyclerView?,
    ) {
        val vh = outer.findViewHolderForAdapterPosition(outerPosition) ?: return
        val inner = findInner(vh) ?: return
        val innerOffset = when (val lm = inner.layoutManager) {
            is NestedViewportLayout -> lm.offsetOfPosition(innerPosition)
            else -> lm?.findViewByPosition(innerPosition)?.top ?: 0   // 普通 LayoutManager：全部已布局
        }
        val top = topWithin(inner, vh.itemView) + innerOffset
        outerLm.scrollToPositionWithOffset(outerPosition, -top + offsetPx)
    }

    /** view 顶部相对 ancestor 顶部的距离 */
    private fun topWithin(view: View, ancestor: View): Int {
        var top = 0
        var v: View = view
        while (v !== ancestor) {
            top += v.top
            v = v.parent as? View ?: break
        }
        return top
    }

    private fun afterNextLayout(view: View, action: () -> Unit) {
        view.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                view.viewTreeObserver.removeOnGlobalLayoutListener(this)
                action()
            }
        })
    }
}
