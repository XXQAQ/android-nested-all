package com.xq.nested.consecutive.compose

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ParentDataModifierNode
import androidx.compose.ui.node.invalidateParentData
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import kotlin.math.max
import kotlin.math.min

/**
 * 连贯滚动容器（Compose 版 ConsecutiveLayout）：子组件像纵向 Column 一样排列，
 * 用 [ConsecutiveScope.consecutiveScrollable] 登记的可滚动子组件（LazyColumn、LazyVerticalGrid、
 * LazyVerticalStaggeredGrid、verticalScroll 的 Column……）高度不超过一屏，容器负责在“滚动自身”和
 * “滚动某个子组件”之间切换，让所有内容像一个整体一样连续滚动。支持吸顶。
 *
 * - 拖动：按在任何位置都可以。按在子组件上时由子组件处理拖动，每一帧都先经过容器分配；
 *   按在普通组件上时由容器处理。
 * - 惯性：无论从哪里松手，都是一条连续的轨迹，跨越子组件时速度不会中断。
 * - 越界效果只出现在整体内容的顶部和底部。子组件建议传 `overscrollEffect = null`，
 *   否则内容滚到头时，子组件自己的越界效果可能出现在页面中间。
 *
 * 限制：
 * - 容器需要有限的高度（例如 fillMaxSize、weight），不能放进另一个纵向滚动容器；
 * - 可滚动子组件必须登记，否则它会按无限高度测量（LazyColumn 会直接报错）；
 * - 暂不支持 reverseLayout 的子列表。
 */
@Composable
fun ConsecutiveColumn(
    modifier: Modifier = Modifier,
    state: ConsecutiveState = rememberConsecutiveState(),
    userScrollEnabled: Boolean = true,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    overscrollEffect: OverscrollEffect? = rememberOverscrollEffect(),
    content: @Composable ConsecutiveScope.() -> Unit,
) {
    val reverseDirection = ScrollableDefaults.reverseDirection(LocalLayoutDirection.current, Orientation.Vertical, false)
    val scope = rememberCoroutineScope()
    val measurePolicy = remember(state) { ConsecutiveMeasurePolicy(state) }
    Layout(
        content = { ConsecutiveScopeInstance.content() },
        modifier = modifier
            .clipToBounds()
            // 按下任何位置：先停止子组件自己的惯性（容器自己的惯性由 scrollable 停止）
            .pointerInput(state) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    state.stopChildScrolls(scope)
                }
            }
            .overscroll(overscrollEffect)
            .scrollable(
                state = state,
                orientation = Orientation.Vertical,
                overscrollEffect = overscrollEffect,
                enabled = userScrollEnabled,
                reverseDirection = reverseDirection,
                flingBehavior = flingBehavior,
            )
            .nestedScroll(state.nestedConnection),
        measurePolicy = measurePolicy,
    )
}

/** [ConsecutiveColumn] 内容里可用的修饰符 */
interface ConsecutiveScope {
    /** 吸顶：滚动到顶部时停在可视区顶部，被后一个吸顶组件顶上去 */
    fun Modifier.consecutiveSticky(): Modifier

    /**
     * 登记为可滚动子组件，[state] 是它自己的滚动状态（LazyListState、LazyGridState、
     * LazyStaggeredGridState、ScrollState 或其他 ScrollableState）。
     * 它的高度会被限制在一屏以内（减去上方吸顶组件的高度），内部滚动由容器统一分配。
     */
    fun Modifier.consecutiveScrollable(state: ScrollableState): Modifier
}

private object ConsecutiveScopeInstance : ConsecutiveScope {
    override fun Modifier.consecutiveSticky(): Modifier = this.then(ConsecutiveChildElement(sticky = true, scrollState = null))
    override fun Modifier.consecutiveScrollable(state: ScrollableState): Modifier =
        this.then(ConsecutiveChildElement(sticky = false, scrollState = state))
}

// ---------------- 子组件的 parentData ----------------

internal class ConsecutiveChildData(var sticky: Boolean = false, var scrollState: ScrollableState? = null)

@Immutable
private data class ConsecutiveChildElement(
    val sticky: Boolean,
    val scrollState: ScrollableState?,
) : ModifierNodeElement<ConsecutiveChildNode>() {
    override fun create() = ConsecutiveChildNode(sticky, scrollState)
    override fun update(node: ConsecutiveChildNode) {
        if (node.sticky != sticky || node.scrollState !== scrollState) {
            node.sticky = sticky
            node.scrollState = scrollState
            node.invalidateParentData()
        }
    }
}

private class ConsecutiveChildNode(
    var sticky: Boolean,
    var scrollState: ScrollableState?,
) : Modifier.Node(), ParentDataModifierNode {
    override fun Density.modifyParentData(parentData: Any?): Any {
        val d = parentData as? ConsecutiveChildData ?: ConsecutiveChildData()
        if (sticky) d.sticky = true
        scrollState?.let { d.scrollState = it }
        return d
    }
}

// ---------------- 测量与布局 ----------------

private class ConsecutiveMeasurePolicy(private val state: ConsecutiveState) : MeasurePolicy {

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        check(constraints.hasBoundedHeight) {
            "ConsecutiveColumn 需要有限的高度（例如 fillMaxSize / weight），不能放进另一个纵向滚动容器"
        }
        val viewport = constraints.maxHeight
        val bounded = constraints.hasBoundedWidth
        val placeables = arrayOfNulls<Placeable>(measurables.size)
        val infos = ArrayList<ChildInfo>(measurables.size)
        var y = 0
        var stickyAbove = 0
        var width = if (bounded) constraints.maxWidth else 0
        for ((i, m) in measurables.withIndex()) {
            val data = m.parentData as? ConsecutiveChildData
            val sticky = data?.sticky == true
            val scroll = data?.scrollState
            val maxH = if (scroll != null) max(0, viewport - stickyAbove) else Constraints.Infinity
            val c = if (bounded) {
                Constraints(minWidth = constraints.maxWidth, maxWidth = constraints.maxWidth, minHeight = 0, maxHeight = maxH)
            } else {
                Constraints(minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0, maxHeight = maxH)
            }
            val p = m.measure(c)
            placeables[i] = p
            if (!bounded) width = max(width, p.width)
            infos += ChildInfo(
                index = i,
                top = y,
                height = p.height,
                sticky = sticky,
                inset = if (sticky) 0 else stickyAbove,
                target = scroll?.let { ConsecutiveTarget.of(it) },
            )
            if (sticky) stickyAbove = p.height
            y += p.height
        }
        state.onMeasured(infos, viewport, max(0, y - viewport))

        return layout(width, viewport) {
            val off = state.placementOffset()
            // 普通子组件：只放置可视区内的（不可见的不放置，也就不绘制）
            for (info in infos) {
                if (info.sticky) continue
                val top = info.top - off
                if (top < viewport && top + info.height > 0) placeables[info.index]!!.place(0, top)
            }
            // 吸顶组件：停在顶部，被后一个吸顶组件顶上去
            val stickies = infos.filter { it.sticky }
            for ((k, s) in stickies.withIndex()) {
                var pos = max(s.top - off, 0)
                val next = stickies.getOrNull(k + 1)
                if (next != null) pos = min(pos, next.top - off - s.height)
                if (pos < viewport && pos + s.height > 0) placeables[s.index]!!.place(0, pos, zIndex = 1f)
            }
        }
    }
}
