package com.xq.nestedrv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.xq.nestedrv.consecutive.ConsecutiveActivity
import com.xq.nestedrv.consecutive.ConsecutiveFragmentsActivity
import com.xq.nestedrv.consecutive.ConsecutiveScenarioActivity
import com.xq.nestedrv.consecutive.DemoViews

/** 总测试页面：每种演示一个入口 */
class DemoHubActivity : Activity() {

    class Entry(val title: String, val desc: String, val intent: () -> Intent)

    /** 分组后的所有入口（测试里也用它逐个打开） */
    val sections: List<Pair<String, List<Entry>>> by lazy {
        listOf(
            "嵌套 RecyclerView" to listOf(
                Entry("RV 套 RV（视口 LayoutManager）", "外层列表的每一项里是一个内层列表，内外都保持复用") {
                    Intent(this, MainActivity::class.java)
                },
            ),
            "ConsecutiveLayout · 综合" to listOf(
                Entry("全部控件综合页", "所有类型的滑动控件和 4 个吸顶标题放在同一页") {
                    Intent(this, ConsecutiveActivity::class.java)
                },
                Entry("多 Fragment 切换", "每个 Fragment 的根布局是 ConsecutiveLayout，用 add / show / hide 切换") {
                    Intent(this, ConsecutiveFragmentsActivity::class.java)
                },
            ),
            "ConsecutiveLayout · 单项" to ConsecutiveScenarioActivity.Scenario.entries.map { s ->
                Entry(s.title, s.desc) { ConsecutiveScenarioActivity.intent(this, s) }
            },
            "Compose" to listOf(
                Entry("ConsecutiveColumn（Compose 版）", "LazyColumn、网格、瀑布流、verticalScroll 和吸顶放在一个容器里连贯滚动") {
                    Intent(this, com.xq.nestedrv.compose.ComposeConsecutiveActivity::class.java)
                },
            ),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = DemoViews.dp(this@DemoHubActivity, 12)
            setPadding(p, p, p, p)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#ECEFF1"))
            addView(column)
        }
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        column.addView(TextView(this).apply {
            text = "NestedRv Demo · 测试目录"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#212121"))
        })
        val gap = DemoViews.dp(this, 8)
        for ((section, entries) in sections) {
            column.addView(TextView(this).apply {
                text = section
                textSize = 13f
                setTextColor(Color.parseColor("#546E7A"))
                setPadding(0, gap * 3, 0, gap)
            })
            for (e in entries) {
                column.addView(TextView(this).apply {
                    text = "${e.title}\n${e.desc}"
                    textSize = 15f
                    setTextColor(Color.parseColor("#212121"))
                    setBackgroundColor(Color.WHITE)
                    setPadding(gap * 2, gap * 2, gap * 2, gap * 2)
                    isClickable = true
                    tag = e.title
                    setOnClickListener { startActivity(e.intent()) }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { bottomMargin = gap })
            }
        }
    }
}
