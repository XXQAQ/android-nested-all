package com.xq.nestedrv.compose

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xq.nested.consecutive.compose.ConsecutiveColumn
import com.xq.nested.consecutive.compose.ConsecutiveScope
import com.xq.nested.consecutive.compose.ConsecutiveState
import com.xq.nested.consecutive.compose.rememberConsecutiveState
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Compose 版连贯滚动演示：头部、吸顶、LazyColumn、横向列表、网格、瀑布流、verticalScroll 的 Column，
 * 全部放在一个 ConsecutiveColumn 里，整体连续滚动
 */
class ComposeConsecutiveActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { DemoScreen() }
    }
}

private fun color(hex: Long) = Color(hex)

@Composable
private fun DemoScreen() {
    val state = rememberConsecutiveState()
    val scope = rememberCoroutineScope()
    Column(
        Modifier
            .fillMaxSize()
            .background(color(0xFFECEFF1))
            .safeDrawingPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color.White)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ToolButton("回顶部") { scope.launch { state.scrollToChild(0) } }
            ToolButton("网格") { scope.launch { state.scrollToChild(SECTION_GRID) } }
            ToolButton("瀑布流") { scope.launch { state.scrollToChild(SECTION_STAGGERED) } }
            ToolButton("↓3000") { scope.launch { state.animateScrollBy(3000f) } }
            ToolButton("↑3000") { scope.launch { state.animateScrollBy(-3000f) } }
        }
        Stats(state)
        ConsecutiveColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            state = state,
        ) {
            Sections()
        }
    }
}

// 子组件下标（scrollToChild 用）
private const val SECTION_GRID = 6
private const val SECTION_STAGGERED = 8

@Composable
private fun ConsecutiveScope.Sections() {
    // 0 头部
    Block(
        "① 头部（普通组件）\n\n在任何位置都可以拖动：按在列表上时由列表处理拖动，每一帧都先经过容器分配；" +
                "惯性无论从哪里松手都是一条连续的轨迹。\n\n惯性中按下只会停住，不会触发点击。",
        0xFF90CAF9,
    )
    // 1 吸顶
    Sticky("吸顶 1 · LazyColumn", 0xFFFFB74D)
    // 2 LazyColumn
    val list = rememberLazyListState()
    LazyColumn(state = list, overscrollEffect = null, modifier = Modifier.consecutiveScrollable(list)) {
        items(80) { i -> Item("LazyColumn 第 $i 项" + " ·".repeat(Random(i).nextInt(0, 20)), 0xFFFFFFFF) }
    }
    // 3 横向列表（不参与纵向连贯滚动）
    LazyRow(
        Modifier
            .fillMaxWidth()
            .height(100.dp)
            .background(Color.White),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(30) { i ->
            Box(
                Modifier
                    .width(120.dp)
                    .height(80.dp)
                    .padding(top = 10.dp)
                    .background(Color.hsv(i * 37f % 360, 0.5f, 0.75f)),
                contentAlignment = Alignment.Center,
            ) { BasicText("横向 $i", style = TextStyle(color = Color.White)) }
        }
    }
    // 4 verticalScroll 的 Column
    val column = rememberScrollState()
    Column(
        Modifier
            .consecutiveScrollable(column)
            .verticalScroll(column)
            .background(color(0xFFFFFDE7))
            .padding(16.dp)
    ) {
        repeat(40) { BasicText("verticalScroll 的 Column 第 ${it + 1} 段：普通 Column 加 verticalScroll，同样可以连贯滚动。\n") }
    }
    // 5 吸顶
    Sticky("吸顶 2 · 网格", 0xFF81C784)
    // 6 网格
    val grid = rememberLazyGridState()
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = grid,
        overscrollEffect = null,
        modifier = Modifier.consecutiveScrollable(grid),
    ) {
        items(150, span = { i -> GridItemSpan(if (i % 10 == 0) 3 else 1) }) { i ->
            Item(if (i % 10 == 0) "—— 网格分组 ${i / 10} ——" else "网格 $i", 0xFFE8F5E9, 72)
        }
    }
    // 7 吸顶
    Sticky("吸顶 3 · 瀑布流", 0xFFCE93D8)
    // 8 瀑布流
    val staggered = rememberLazyStaggeredGridState()
    LazyVerticalStaggeredGrid(
        columns = StaggeredGridCells.Fixed(2),
        state = staggered,
        overscrollEffect = null,
        modifier = Modifier.consecutiveScrollable(staggered),
    ) {
        items(120) { i -> Item("瀑布流 $i" + "\n·".repeat(Random(i + 7).nextInt(0, 8)), 0xFFF3E5F5) }
    }
    // 9 底部
    Block("底部（普通组件）", 0xFFB0BEC5, 160)
}

@Composable
private fun Block(text: String, bg: Long, minHeightDp: Int = 0) = Box(
    Modifier
        .fillMaxWidth()
        .then(if (minHeightDp > 0) Modifier.height(minHeightDp.dp) else Modifier)
        .background(color(bg))
        .padding(16.dp),
    contentAlignment = if (minHeightDp > 0) Alignment.Center else Alignment.TopStart,
) { BasicText(text, style = TextStyle(color = color(0xFF212121), fontSize = 14.sp)) }

@Composable
private fun ConsecutiveScope.Sticky(text: String, bg: Long) = Box(
    Modifier
        .consecutiveSticky()
        .fillMaxWidth()
        .height(44.dp)
        .background(color(bg))
        .padding(horizontal = 16.dp),
    contentAlignment = Alignment.CenterStart,
) { BasicText(text, style = TextStyle(fontWeight = FontWeight.Bold, color = color(0xFF212121))) }

@Composable
private fun Item(text: String, bg: Long, heightDp: Int = 0) {
    val context = LocalContext.current
    Box(
        Modifier
            .fillMaxWidth()
            .then(if (heightDp > 0) Modifier.height(heightDp.dp) else Modifier)
            .padding(1.dp)
            .background(color(bg))
            .clickable { Toast.makeText(context, "点击了 $text".lines().first(), Toast.LENGTH_SHORT).show() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) { BasicText(text, style = TextStyle(color = color(0xFF212121), fontSize = 14.sp)) }
}

@Composable
private fun ToolButton(text: String, onClick: () -> Unit) = Box(
    Modifier
        .clickable(onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 12.dp)
) { BasicText(text, style = TextStyle(color = color(0xFF1565C0))) }

@Composable
private fun Stats(state: ConsecutiveState) = BasicText(
    "容器 offset ${state.offset.toInt()} / ${state.maxOffset} | 累计滚动 ${state.totalScrolled.toInt()}\n" +
            "到顶 ${!state.canScrollBackward} | 到底 ${!state.canScrollForward} | 惯性/拖动 ${state.isScrollInProgress}",
    Modifier
        .fillMaxWidth()
        .background(color(0xFF263238))
        .padding(6.dp),
    style = TextStyle(color = color(0xFFB2FF59), fontSize = 11.sp, fontFamily = FontFamily.Monospace),
)
