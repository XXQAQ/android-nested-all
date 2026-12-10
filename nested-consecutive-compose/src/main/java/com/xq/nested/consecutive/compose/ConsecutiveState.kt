package com.xq.nested.consecutive.compose

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun rememberConsecutiveState(initialOffset: Float = 0f): ConsecutiveState =
    rememberSaveable(saver = ConsecutiveState.Saver) { ConsecutiveState(initialOffset) }

/** 一个子组件在上一次测量时的位置（容器内容坐标，px） */
internal class ChildInfo(
    val index: Int,
    val top: Int,
    val height: Int,
    val sticky: Boolean,
    /** 它上方最近的吸顶组件的高度：可滚动子组件钉在吸顶组件下方 */
    val inset: Int,
    val target: ConsecutiveTarget?,
) {
    /** 钉住位置：容器滚到这里时，它正好占满吸顶组件下方的可视区，只有这时它的内部才会滚动 */
    val pin: Int get() = top - inset
    val bottom: Int get() = top + height
}

/**
 * [ConsecutiveColumn] 的状态，同时也是整个内容的 [ScrollableState]：
 * dispatchRawDelta / animateScrollBy / scroll 都是“整体滚动”，会按位置分配给容器自身和各个子组件。
 *
 * 分配规则（与 View 版 ConsecutiveLayout 相同）：
 * - 某个可滚动子组件正好钉住、且还能往这个方向滚 → 交给它；
 * - 否则移动容器自身，但最多移动到下一个“还能滚的子组件”的钉住位置为止。
 * 所有数值都是真实消费量，所以 [totalScrolled] 始终等于内容的真实偏移（跳转除外）。
 */
@Stable
class ConsecutiveState(initialOffset: Float = 0f) : ScrollableState {

    private val offsetState = mutableFloatStateOf(initialOffset)
    private val maxOffsetState = mutableIntStateOf(Int.MAX_VALUE)

    /** 容器自身的滚动位置（px） */
    val offset: Float get() = offsetState.floatValue

    /** 容器自身最多能滚多少（px），测量后才有效 */
    val maxOffset: Int get() = maxOffsetState.intValue

    /** 累计的整体滚动量（容器 + 所有子组件），> 0 表示向末尾。跳转（scrollToChild）不计入 */
    var totalScrolled by mutableFloatStateOf(0f)
        private set

    internal var children: List<ChildInfo> = emptyList()
        private set
    private var scrollables: List<ChildInfo> = emptyList()
    private var viewport = 0

    private val delegate = ScrollableState { delta -> route(delta) }

    override fun dispatchRawDelta(delta: Float): Float = delegate.dispatchRawDelta(delta)

    override suspend fun scroll(scrollPriority: MutatePriority, block: suspend ScrollScope.() -> Unit) =
        delegate.scroll(scrollPriority, block)

    /**
     * 整体是否正在滚动：容器自己的拖动 / 惯性，或者任何一个子组件正在自己处理拖动 / 惯性
     *（按在列表上拖动时，是列表自己处理手势，每一帧经过容器分配）
     */
    override val isScrollInProgress: Boolean
        get() = delegate.isScrollInProgress || scrollableStates.any { it.isScrollInProgress }

    /**
     * 可滚动子组件的状态列表。用 snapshot 状态保存，读取 [isScrollInProgress] 的地方在子组件增减时也会更新；
     * 只在列表真正变化时才写入，避免每次测量都触发重组
     */
    private var scrollableStates by mutableStateOf<List<ScrollableState>>(emptyList())

    override val canScrollForward: Boolean
        get() = offset < maxOffset || scrollables.any { it.target!!.canScroll(1) }

    override val canScrollBackward: Boolean
        get() = offset > 0f || scrollables.any { it.target!!.canScroll(-1) }

    // ---------------- 跳转 ----------------

    /**
     * 直接定位到第 [index] 个子组件：它的顶部贴到可视区顶部（吸顶组件下方）。
     * 内容保持连续：它前面的可滚动子组件都滚到末尾，它和它后面的都回到开头。会停止正在进行的惯性。
     */
    suspend fun scrollToChild(index: Int) = scroll { requestScrollToChild(index) }

    /** 同 [scrollToChild]，但不停止正在进行的滚动，可以在非挂起的地方调用 */
    fun requestScrollToChild(index: Int) {
        val target = children.getOrNull(index) ?: return
        for (c in scrollables) {
            val t = c.target!!
            if (c.index < index) {
                if (t.canScroll(1)) t.scrollToEnd()
            } else if (t.canScroll(-1)) t.scrollToStart()
        }
        offsetState.floatValue = target.pin.coerceIn(0, max(0, maxOffset)).toFloat()
    }

    // ---------------- 分配 ----------------

    /** 不足 1px 的滚动量：留到下一次一起分配 */
    private var carry = 0f

    /**
     * 只按整像素分配。子组件（LazyColumn 等）虽然接受小数，但位置是整数，不足 1px 的部分它们自己暂存，
     * 滚到边界时会直接丢掉——如果按小数分配，报告的滚动量就会和真实位置慢慢偏离。
     * 由容器自己暂存小数部分，每一个报告出去的像素都对应真实的移动。
     */
    internal fun route(delta: Float): Float {
        if (delta == 0f || children.isEmpty()) return 0f
        val dir = if (delta > 0) 1 else -1
        if (!(if (dir > 0) canScrollForward else canScrollBackward)) {
            carry = 0f
            return 0f
        }
        val total = delta + carry
        val whole = total.toInt()              // 向 0 取整
        if (whole == 0) {
            carry = total
            return delta
        }
        val used = routeWhole(whole.toFloat())
        return if (used == whole.toFloat()) {
            carry = total - whole
            delta
        } else {
            carry = 0f                          // 到头了：丢掉小数部分，只报告真实消费
            used
        }
    }

    private fun routeWhole(delta: Float): Float {
        val maxOff = max(0, maxOffset).toFloat()
        var off = offsetState.floatValue.coerceIn(0f, maxOff)
        normalizeOffscreen(off)
        var rest = delta
        var used = 0f
        var exhausted = 0L          // 本次分配中已经滚不动的子组件（按下标的位掩码，最多 64 个可滚动子组件）
        var guard = 0
        while (abs(rest) > EPSILON && guard++ < MAX_STEPS) {
            val dir = if (rest > 0) 1 else -1
            // 1. 正好钉住、还能往这个方向滚的子组件
            var pinnedK = -1
            for ((k, c) in scrollables.withIndex()) {
                if (k < 64 && exhausted and (1L shl k) != 0L) continue
                if (c.pin.toFloat() == off && c.target!!.canScroll(dir)) {
                    pinnedK = k
                    break
                }
            }
            if (pinnedK >= 0) {
                val u = scrollables[pinnedK].target!!.scrollBy(rest).roundToInt().toFloat()
                // 声称能滚、实际没滚（例如还没测量）：本次不再找它，避免死循环
                if (u == 0f && pinnedK < 64) exhausted = exhausted or (1L shl pinnedK)
                used += u
                rest -= u
                continue
            }
            // 2. 移动容器自身，最多到下一个还能滚的子组件的钉住位置
            val stop: Float
            if (dir > 0) {
                var s = maxOff
                for (c in scrollables) if (c.pin > off && c.pin < s && c.target!!.canScroll(1)) s = c.pin.toFloat()
                stop = s
                if (stop <= off) break
            } else {
                var s = 0f
                for (c in scrollables) if (c.pin < off && c.pin > s && c.target!!.canScroll(-1)) s = c.pin.toFloat()
                stop = s
                if (stop >= off) break
            }
            val step = if (dir > 0) min(rest, stop - off) else max(rest, stop - off)
            off = if (step == stop - off) stop else off + step      // 到达钉住位置时精确落在整数上
            used += step
            rest -= step
        }
        offsetState.floatValue = off
        if (used != 0f) totalScrolled += used
        return used
    }

    /**
     * 完全在屏幕外的可滚动子组件归位：上方的滚到末尾、下方的滚到开头，保证再次滚入时内容是连续的
     *（例如 app 代码在它不可见时调用了 scrollToItem，或者数据变化导致它的位置变化）
     */
    private fun normalizeOffscreen(off: Float) {
        for (c in scrollables) {
            val t = c.target!!
            if (c.bottom <= off) {
                if (t.canScroll(1)) t.scrollToEnd()
            } else if (c.top >= off + viewport) {
                if (t.canScroll(-1)) t.scrollToStart()
            }
        }
    }

    // ---------------- 测量 ----------------

    /** 测量后更新子组件位置；布局变化时以“当前钉住的子组件”为锚点保持位置 */
    internal fun onMeasured(list: List<ChildInfo>, viewportHeight: Int, maxOff: Int) {
        Snapshot.withoutReadObservation {
            val off = offsetState.floatValue
            var newOff = off
            val anchor = scrollables.firstOrNull { it.pin.toFloat() == off && it.target!!.canScroll(-1) }
            if (anchor != null) {
                val now = list.firstOrNull { it.target?.state === anchor.target!!.state }
                if (now != null && now.pin != anchor.pin) newOff = now.pin.toFloat()
            }
            newOff = newOff.coerceIn(0f, maxOff.toFloat())
            children = list
            scrollables = list.filter { it.target != null }
            val states = scrollables.map { it.target!!.state }
            val old = scrollableStates
            if (old.size != states.size || old.indices.any { old[it] !== states[it] }) scrollableStates = states
            viewport = viewportHeight
            if (maxOffsetState.intValue != maxOff) maxOffsetState.intValue = maxOff
            if (newOff != off) offsetState.floatValue = newOff
        }
    }

    /** 布局时实际使用的容器偏移（整数 px） */
    internal fun placementOffset(): Int = offsetState.floatValue.coerceIn(0f, max(0, maxOffset).toFloat()).toInt()

    // ---------------- 子组件自己处理的拖动 / 惯性 ----------------

    /**
     * 子组件（LazyColumn 等）自己处理拖动和惯性时，每一帧都会先经过这里（预滚动）：
     * 全部按位置分配，子组件不会“没钉住就自己先滚”。惯性也是逐帧经过这里，所以无论从哪里松手，
     * 惯性都是一条连续的轨迹。
     */
    internal val nestedConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            val used = route(-available.y)      // 嵌套滑动的 y < 0 表示向内容末尾滚动
            return Offset(0f, -used)
        }
    }

    /** 停止所有子组件自己的惯性（按下容器任意位置时调用） */
    internal fun stopChildScrolls(scope: CoroutineScope) {
        for (c in scrollables) {
            val s = c.target!!.state
            if (s.isScrollInProgress) scope.launch { s.stopScroll() }
        }
    }

    companion object {
        private const val EPSILON = 0.001f
        private const val MAX_STEPS = 64

        val Saver: Saver<ConsecutiveState, Float> = Saver(
            save = { it.offset },
            restore = { ConsecutiveState(it) },
        )
    }
}
