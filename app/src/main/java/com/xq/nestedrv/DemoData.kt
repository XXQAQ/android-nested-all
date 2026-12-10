package com.xq.nestedrv

import kotlin.random.Random

data class ChildItem(
    val id: Long,
    val text: String,
    val blockHeightDp: Int,      // 色块高度，0 = 无色块
    val asyncGrowDp: Int,        // “异步加载”后色块额外增加的高度
    val color: Int,
    var expanded: Boolean = false,
)

data class Group(val id: Long, val items: MutableList<ChildItem>)

/** 测试统计 */
object Stats {
    var created = 0
    var bound = 0
    var asyncHeight = false
    var highlightId = -1L
    fun reset() { created = 0; bound = 0 }
}

object DemoData {
    private var nextId = 1L
    private val words = ("嵌套 列表 复用 高度 不固定 测量 布局 回收 缓存 滚动 可视区 外层 内层 " +
            "RecyclerView LayoutManager ViewHolder wrap_content item decoration").split(" ")

    /** 每组子项数量：覆盖空组、少量、大量 */
    private val sizes = intArrayOf(0, 1, 3, 8, 20, 50, 120, 300, 1000)

    fun generate(groupCount: Int = 40, seed: Int = Random.nextInt()): MutableList<Group> {
        val r = Random(seed)
        return MutableList(groupCount) { g ->
            val n = if (g == 1) 1000 else sizes[r.nextInt(sizes.size)]
            Group(g.toLong(), MutableList(n) { newChild(r) })
        }
    }

    fun newChild(r: Random = Random): ChildItem {
        val sentence = List(1 + r.nextInt(40)) { words[r.nextInt(words.size)] }.joinToString(" ")
        val block = if (r.nextInt(3) == 0) 20 + r.nextInt(120) else 0
        val grow = if (r.nextInt(4) == 0) 30 + r.nextInt(80) else 0
        val color = 0xFF000000.toInt() or (r.nextInt(0x808080) + 0x404040)
        return ChildItem(nextId++, sentence, block, grow, color)
    }
}
