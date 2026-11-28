package cn.adgry.maling.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Calendar
import java.util.Locale
import java.util.TreeMap

private val Mono = FontFamily.Monospace

/** 聚合数据（从会话 JSON 全量统计） */
data class FullStats(
    val byDay: Map<Long, DayUsage>,
    val byModel: Map<String, ModelUsage>,
    val totalRequests: Int,
    val totalSessions: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedTokens: Long,
    val peakDayTokens: Long,
    val curStreak: Int,
    val maxStreak: Int,
    val toolCalls: Int = 0,
) {
    val totalTokens get() = inputTokens + outputTokens
    val cacheHitRate: Int get() = if (inputTokens > 0) (cachedTokens * 100 / inputTokens).toInt() else 0
    val freshInput get() = (inputTokens - cachedTokens).coerceAtLeast(0L)
}

data class DayUsage(
    val messages: Int = 0,
    val input: Long = 0,
    val output: Long = 0,
    val cached: Long = 0,
    val requests: Int = 0,
)

data class ModelUsage(
    val input: Long = 0,
    val output: Long = 0,
    val requests: Int = 0,
)

/** 常见模型粗估价格（美元/百万 token：输入, 输出） */
private fun modelPrice(model: String): Pair<Double, Double>? = when {
    model.contains("gpt-4o", true) -> 2.5 to 10.0
    model.contains("gpt-4.1", true) -> 2.0 to 8.0
    model.contains("gpt-5", true) || Regex("(?i)\\bo[34]\\b").containsMatchIn(model) -> 1.25 to 10.0
    model.contains("claude-opus", true) -> 15.0 to 75.0
    model.contains("claude-sonnet", true) -> 3.0 to 15.0
    model.contains("claude-3-5-haiku", true) || model.contains("haiku", true) -> 0.8 to 4.0
    model.contains("deepseek-chat", true) || model.contains("deepseek-v3", true) -> 0.27 to 1.1
    model.contains("deepseek", true) -> 0.55 to 2.19
    model.contains("gemini-2.5-pro", true) -> 1.25 to 10.0
    model.contains("gemini", true) -> 0.075 to 0.3
    model.contains("glm-4", true) || model.contains("glm-5", true) -> 0.6 to 2.2
    model.contains("qwen", true) -> 0.4 to 1.2
    model.contains("kimi", true) -> 0.6 to 2.5
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StatsScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    showTopBar: Boolean = false,
) {
    val context = LocalContext.current
    val sessionsFlow by vm.sessions.collectAsState()
    val activeSessionFlow by vm.activeSession.collectAsState()
    var stats by remember { mutableStateOf<FullStats?>(null) }
    var period by remember { mutableIntStateOf(4) } // 0日 1周 2月 3年 4累计

    // Read-only: MaLingApp.onCreate() increments launch_count ONCE per cold start in "stats" prefs.
    val launches = remember(context) {
        context.getSharedPreferences("stats", Context.MODE_PRIVATE).getInt("launch_count", 1).coerceAtLeast(1)
    }

    LaunchedEffect(sessionsFlow.size, activeSessionFlow?.messages?.size) {
        stats = withContext(Dispatchers.IO) {
            val sessions = vm.sessionRepo.list()
            val byDay = TreeMap<Long, DayUsage>()
            val byModel = HashMap<String, ModelUsage>()
            var total = 0
            sessions.forEach { s ->
                s.messages.forEach { m ->
                    val hasTokens = m.inputTokens + m.outputTokens > 0L
                    if (!hasTokens && m.role != "user") return@forEach
                    total++
                    val c = Calendar.getInstance()
                    c.timeInMillis = if (m.timestamp > 0) m.timestamp else s.updatedAt
                    val key = c.get(Calendar.YEAR) * 10000L + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
                    val day = byDay.getOrPut(key) { DayUsage() }
                    byDay[key] = day.copy(
                        messages = day.messages + 1,
                        input = day.input + m.inputTokens,
                        output = day.output + m.outputTokens,
                        cached = day.cached + m.cachedTokens,
                        requests = day.requests + if (m.outputTokens > 0) 1 else 0,
                    )
                    if (hasTokens) {
                        val modelName = m.model?.takeIf { it.isNotBlank() } ?: "未知"
                        val mu = byModel.getOrPut(modelName) { ModelUsage() }
                        byModel[modelName] = mu.copy(
                            input = mu.input + m.inputTokens,
                            output = mu.output + m.outputTokens,
                            requests = mu.requests + if (m.outputTokens > 0) 1 else 0,
                        )
                    }
                }
            }

            // Active usage days (days with actual AI replies/tokens — consistent with 7-day active count)
            val activeDaySet = byDay.filterValues { it.requests > 0 || (it.input + it.output) > 0L }.keys
            val activeDaysDesc = activeDaySet.sortedDescending()
            var cur = 0
            val todayCal = Calendar.getInstance()
            val tKey = todayCal.get(Calendar.YEAR) * 10000L +
                (todayCal.get(Calendar.MONTH) + 1) * 100 +
                todayCal.get(Calendar.DAY_OF_MONTH)
            if (activeDaysDesc.isNotEmpty()) {
                val yesterdayKey = prevDayKey(tKey)
                var probe = when (activeDaysDesc[0]) {
                    tKey -> tKey
                    yesterdayKey -> yesterdayKey
                    else -> -1L
                }
                while (probe > 0L && activeDaySet.contains(probe)) {
                    cur++
                    probe = prevDayKey(probe)
                }
            }

            var maxS = 0
            var run = 0
            var prev = -1L
            activeDaySet.sorted().forEach { d ->
                run = if (prev > 0L && d == nextDayKey(prev)) run + 1 else 1
                if (run > maxS) maxS = run
                prev = d
            }

            var inTok = 0L
            var outTok = 0L
            var cacheTok = 0L
            var tools = 0
            byDay.values.forEach {
                inTok += it.input
                outTok += it.output
                cacheTok += it.cached
            }
            var peak = 0L
            byDay.values.forEach {
                val t = it.input + it.output
                if (t > peak) peak = t
            }
            sessions.forEach { s ->
                s.messages.forEach { m -> tools += m.toolCalls.size + if (m.role == "tool") 1 else 0 }
            }
            FullStats(byDay, byModel, total, sessions.size, inTok, outTok, cacheTok, peak, cur, maxS, tools)
        }
    }

    @Composable
    fun Body(bodyModifier: Modifier) {
        val st = stats
        if (st == null) {
            Box(bodyModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return
        }

        val periodDays = when (period) { 0 -> 1; 1 -> 7; 2 -> 30; 3 -> 365; else -> -1 }
        val filtered = if (periodDays < 0) st.byDay else {
            val cal = Calendar.getInstance()
            cal.add(Calendar.DAY_OF_YEAR, -(periodDays - 1))
            val from = cal.get(Calendar.YEAR) * 10000L + (cal.get(Calendar.MONTH) + 1) * 100 + cal.get(Calendar.DAY_OF_MONTH)
            st.byDay.filterKeys { k -> k >= from }
        }
        val fIn = filtered.values.sumOf { it.input }
        val fOut = filtered.values.sumOf { it.output }
        val fCached = filtered.values.sumOf { it.cached }
        val fReq = filtered.values.sumOf { it.requests }
        val fCost = run {
            val ratio = if (st.totalTokens > 0) (fIn + fOut).toDouble() / st.totalTokens else 0.0
            st.byModel.entries.mapNotNull { (model, u) ->
                val price = modelPrice(model) ?: return@mapNotNull null
                (u.input / 1e6 * price.first + u.output / 1e6 * price.second) * ratio
            }.sum()
        }
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

        Column(
            bodyModifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 周期选择（支持横向滚动防窄屏溢出）
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf("每日", "每周", "每月", "每年", "累计").forEachIndexed { i, label ->
                    FilterChip(
                        selected = period == i,
                        onClick = { period = i },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }

            // 总览卡
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        "Token 使用",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    )
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            fmtTok(fIn + fOut),
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            "  tokens",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        StatSmall("请求", "$fReq")
                        StatSmall("工具调用", "${st.toolCalls}")
                        StatSmall("缓存命中", if (fIn > 0) "${fCached * 100 / fIn}%" else "-")
                    }
                    if (fCost > 0.0) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "周期费用 ≈ $${String.format(Locale.US, "%.2f", fCost)}（按公开价目估算）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                        )
                    }
                }
            }

            // 缓存节省 + 输出（跟随当前所选周期）
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("缓存节省", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmtTok(fCached), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color(0xFF9E9E24))
                    }
                }
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("周期输出", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmtTok(fOut), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color(0xFFEA8600))
                    }
                }
            }

            // 连续/峰值
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("当前连续", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${st.curStreak} 天", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                }
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("最长连续", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${st.maxStreak} 天", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    }
                }
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("单日峰值", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmtTok(st.peakDayTokens), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }

            // Token 构成（0 token 显示干净空态而非 100% 3色条）
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("Token 构成", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    val totalF = fIn + fOut
                    if (totalF <= 0L) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(14.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "当前周期暂无 Token 消耗记录",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val fresh = st.freshInputOf(fIn, fCached)
                        Row(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp))) {
                            if (fresh > 0L) {
                                Box(Modifier.weight(fresh.toFloat()).fillMaxHeight().background(Color(0xFF4285F4)))
                            }
                            if (fCached > 0L) {
                                Box(Modifier.weight(fCached.toFloat()).fillMaxHeight().background(Color(0xFF9E9E24)))
                            }
                            if (fOut > 0L) {
                                Box(Modifier.weight(fOut.toFloat()).fillMaxHeight().background(Color(0xFFEA8600)))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            LegendDot(Color(0xFF4285F4), "未缓存输入 ${fmtTok(fresh)}")
                            LegendDot(Color(0xFF9E9E24), "缓存读取 ${fmtTok(fCached)}")
                            LegendDot(Color(0xFFEA8600), "输出 ${fmtTok(fOut)}")
                        }
                    }
                }
            }

            // 最近 7 天统计
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    val cal = Calendar.getInstance()
                    cal.add(Calendar.DAY_OF_YEAR, -6)
                    val last7 = (0..6).map { d ->
                        val c = Calendar.getInstance().apply { timeInMillis = cal.timeInMillis }
                        c.add(Calendar.DAY_OF_YEAR, d)
                        val key = c.get(Calendar.YEAR) * 10000L + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
                        val u = st.byDay[key]
                        val toks = (u?.input ?: 0L) + (u?.output ?: 0L)
                        val active = (u?.requests ?: 0) > 0 || toks > 0L
                        toks to active
                    }
                    val maxV = (last7.maxOfOrNull { it.first } ?: 1L).coerceAtLeast(1L)
                    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.Bottom) {
                        last7.forEachIndexed { i, (v, _) ->
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(0.62f)
                                        .height((v.toFloat() / maxV * 34f).coerceAtLeast(3f).dp)
                                        .background(
                                            if (v > 0L) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f + 0.6f * v / maxV)
                                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.4f else 0.55f),
                                            RoundedCornerShape(4.dp),
                                        ),
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    listOf("一", "二", "三", "四", "五", "六", "日")[(cal.get(Calendar.DAY_OF_WEEK) + 5 + i) % 7],
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "最近 7 天 ${fmtTok(last7.sumOf { it.first })} tokens · 活跃 ${last7.count { it.second }} 天",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 活跃热力图（近 53 周）
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("消息热力图", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.weight(1f))
                        Text("近 1 年", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(8.dp))
                    val today = LocalDate.now()
                    val startSunday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)).minusWeeks(52)
                    val numWeeks = 53
                    val byLocalDate = remember(st.byDay) {
                        HashMap<LocalDate, Int>().apply {
                            st.byDay.forEach { (k, u) ->
                                runCatching {
                                    val y = (k / 10000).toInt()
                                    val mo = ((k / 100) % 100).toInt()
                                    val d = (k % 100).toInt()
                                    this[LocalDate.of(y, mo, d)] = u.messages
                                }
                            }
                        }
                    }
                    val activeCounts = byLocalDate.values.filter { it > 0 }.sorted()
                    val q1 = activeCounts.getOrElse((activeCounts.size * 0.25).toInt()) { 1 }
                    val q2 = activeCounts.getOrElse((activeCounts.size * 0.50).toInt()) { 2 }
                    val q3 = activeCounts.getOrElse((activeCounts.size * 0.75).toInt()) { 3 }
                    val cellSize = 11.dp
                    val cellSpacing = 2.dp
                    val colStep = cellSize + cellSpacing
                    val emptyCellColor = if (isDark) {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f)
                    }
                    val futureCellColor = emptyCellColor.copy(alpha = 0.30f)

                    // Build distinct, non-overlapping month labels positioned cleanly across week columns
                    val monthLabels = remember(startSunday) {
                        val list = mutableListOf<Pair<Int, String>>()
                        var lastWeekIdx = -4
                        for (weekIdx in 0 until numWeeks) {
                            val weekStart = startSunday.plusDays((weekIdx * 7).toLong())
                            val firstOfMonth = (0..6).map { weekStart.plusDays(it.toLong()) }.firstOrNull { it.dayOfMonth == 1 }
                            if (firstOfMonth != null && weekIdx - lastWeekIdx >= 3) {
                                val label = if (firstOfMonth.monthValue == 1) {
                                    "${firstOfMonth.year}"
                                } else {
                                    "${firstOfMonth.monthValue}月"
                                }
                                list += weekIdx to label
                                lastWeekIdx = weekIdx
                            }
                        }
                        list
                    }

                    val scrollState = rememberScrollState(initial = Int.MAX_VALUE)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Column(Modifier.width(14.dp), verticalArrangement = Arrangement.spacedBy(cellSpacing)) {
                            Spacer(Modifier.height(16.dp))
                            listOf("", "一", "", "三", "", "五", "").forEach { label ->
                                Box(Modifier.size(cellSize), contentAlignment = Alignment.Center) {
                                    if (label.isNotEmpty()) {
                                        Text(
                                            label,
                                            fontSize = 9.sp,
                                            lineHeight = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        Column(Modifier.horizontalScroll(scrollState), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            // Unclipped month header strip using horizontal offsets
                            Box(
                                Modifier
                                    .width(colStep * numWeeks + 24.dp)
                                    .height(16.dp),
                            ) {
                                monthLabels.forEach { (weekIdx, text) ->
                                    Text(
                                        text = text,
                                        fontSize = 10.sp,
                                        lineHeight = 12.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.offset(x = colStep * weekIdx),
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(cellSpacing)) {
                                for (weekIdx in 0 until numWeeks) {
                                    Column(verticalArrangement = Arrangement.spacedBy(cellSpacing)) {
                                        for (dow in 0..6) {
                                            val date = startSunday.plusDays((weekIdx * 7 + dow).toLong())
                                            val isFuture = date.isAfter(today)
                                            val count = if (isFuture) 0 else (byLocalDate[date] ?: 0)
                                            val color = when {
                                                isFuture -> futureCellColor
                                                count == 0 -> emptyCellColor
                                                count <= q1 -> MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                                                count <= q2 -> MaterialTheme.colorScheme.primary.copy(alpha = 0.52f)
                                                count <= q3 -> MaterialTheme.colorScheme.primary.copy(alpha = 0.76f)
                                                else -> MaterialTheme.colorScheme.primary
                                            }
                                            Box(Modifier.size(cellSize).clip(RoundedCornerShape(2.5.dp)).background(color))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("少", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        listOf(0f, 0.28f, 0.52f, 0.76f, 1f).forEach { a ->
                            Box(
                                Modifier
                                    .size(10.dp)
                                    .clip(RoundedCornerShape(2.5.dp))
                                    .background(if (a == 0f) emptyCellColor else MaterialTheme.colorScheme.primary.copy(alpha = a)),
                            )
                        }
                        Text("多", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // 模型累计排行
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("模型累计", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    val models = st.byModel.entries.sortedByDescending { it.value.input + it.value.output }.take(10)
                    if (models.isEmpty()) {
                        Text("暂无模型调用记录", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        val maxTok = (models.firstOrNull()?.let { it.value.input + it.value.output } ?: 1L).coerceAtLeast(1L)
                        models.forEach { (model, u) ->
                            val tok = u.input + u.output
                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Row(Modifier.fillMaxWidth()) {
                                    Text(
                                        model.substringAfterLast('/'),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = Mono,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "${fmtTok(tok)} · ${u.requests}次",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Box(
                                    Modifier
                                        .fillMaxWidth((tok.toFloat() / maxTok).coerceIn(0.02f, 1f))
                                        .height(6.dp)
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.65f), RoundedCornerShape(3.dp)),
                                )
                            }
                        }
                    }
                }
            }

            // 设备与应用信息
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("设备信息", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    InfoRow("应用版本", "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    InfoRow("启动次数", "$launches 次")
                    InfoRow("会话总数", "${st.totalSessions} 个")
                    InfoRow("设备", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                    InfoRow("系统", "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
                    InfoRow("架构", android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "-")
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showTopBar) {
        Scaffold(
            modifier = modifier,
            topBar = {
                TopAppBar(
                    title = { Text("使用统计") },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                    },
                )
            },
        ) { padding ->
            Body(Modifier.padding(padding))
        }
    } else {
        Body(modifier)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = Mono)
    }
}

private fun FullStats.freshInputOf(fIn: Long, fCached: Long) = (fIn - fCached).coerceAtLeast(0L)

@Composable
private fun StatSmall(label: String, value: String) {
    Column(Modifier.padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f))
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun LegendDot(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(8.dp).background(color, RoundedCornerShape(2.dp)))
        Text(text, style = MaterialTheme.typography.labelSmall)
    }
}

private fun fmtTok(n: Long): String = when {
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1e6)
    n >= 1_000 -> String.format(Locale.US, "%.1fk", n / 1e3)
    else -> "$n"
}

private fun prevDayKey(key: Long): Long {
    val c = Calendar.getInstance()
    c.set((key / 10000).toInt(), ((key / 100) % 100).toInt() - 1, (key % 100).toInt())
    c.add(Calendar.DAY_OF_YEAR, -1)
    return c.get(Calendar.YEAR) * 10000L + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
}

private fun nextDayKey(key: Long): Long {
    val c = Calendar.getInstance()
    c.set((key / 10000).toInt(), ((key / 100) % 100).toInt() - 1, (key % 100).toInt())
    c.add(Calendar.DAY_OF_YEAR, 1)
    return c.get(Calendar.YEAR) * 10000L + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
}
