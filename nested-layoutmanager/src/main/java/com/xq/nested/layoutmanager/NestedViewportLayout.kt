package com.xq.nested.layoutmanager

/**
 * 嵌套内层 LayoutManager 的公共能力：[NestedViewportLayoutManager]（线性）
 * 和 [NestedViewportGridLayoutManager]（网格）都实现了它，供 [NestedScrollHelper] 和调试统计使用。
 */
interface NestedViewportLayout {

    /** 要求下一次测量时把 0..position 全部精确测量（跳转前调用，会触发重新布局） */
    fun requireExactUpTo(position: Int)

    /** position 在内层中的 top（含 paddingTop）。position 之前的项都已测量时才精确 */
    fun offsetOfPosition(position: Int): Int

    // ---------------- 调试信息 ----------------

    /** 已测量的 item 数 */
    val measuredItemCount: Int

    /** 当前缓存的 item 总数 */
    val knownItemCount: Int

    /** 当前布局出来的 position 区间 */
    val laidOutRange: IntRange

    /** 因可视区变化触发的增量布局次数 */
    val syncCount: Int
}
