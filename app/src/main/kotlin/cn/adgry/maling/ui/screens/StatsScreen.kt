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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.BuildConfig
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.provider.ModelRegistry
import cn.adgry.maling.ui.components.CostBudgetCard
import cn.adgry.maling.ui.components.ModelLeaderboardCard
import cn.adgry.maling.util.CostBudgetEvaluator
import cn.adgry.maling.util.CostBudgetLevel
import cn.adgry.maling.util.CostBudgetStatus
import cn.adgry.maling.util.LeaderboardReport
import cn.adgry.maling.util.LeaderboardSort
import cn.adgry.maling.util.ModelLeaderboardAnalyzer
import cn.adgry.maling.util.ModelPricing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
    val toolCalls: Int = 0,
)

data class ModelUsage(
    val input: Long = 0,
    val output: Long = 0,
    val cached: Long = 0,
    val requests: Int = 0,
)

private class BudgetEvalMark(
    val sessionsRef: List<ChatSession>,
    val dailyBudgetUsd: Double,
    val monthlyBudgetUsd: Double,
    val modelCaps: Map<String, ModelRegistry.ModelCapsOverride>,
) {
    fun matches(
        sessions: List<ChatSession>,
        daily: Double,
        monthly: Double,
        caps: Map<String, ModelRegistry.ModelCapsOverride>,
    ): Boolean = sessionsRef === sessions &&
        dailyBudgetUsd == daily &&
        monthlyBudgetUsd == monthly &&
        modelCaps == caps
}

private data class InitialStatsBundle(
    val sessions: List<ChatSession>,
    val stats: FullStats,
    val leaderboard: LeaderboardReport,
    val budgetStatus: CostBudgetStatus,
    val settingsSnapshot: AppSettings,
)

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
    val settingsState by vm.settings.collectAsState(initial = null)
    var stats by remember { mutableStateOf<FullStats?>(null) }
    var loadedSessions by remember { mutableStateOf<List<ChatSession>>(emptyList()) }
    var period by remember { mutableIntStateOf(4) } // 0日 1周 2月 3年 4累计
    var sortBy by remember { mutableStateOf(LeaderboardSort.USAGE) }
    var leaderboardReport by remember { mutableStateOf<LeaderboardReport?>(null) }
    var leaderboardComputedPeriod by remember { mutableIntStateOf(-1) }
    var budgetStatus by remember { mutableStateOf<CostBudgetStatus?>(null) }
    var budgetEvalMark by remember { mutableStateOf<BudgetEvalMark?>(null) }

    // Read-only: MaLingApp.onCreate() increments launch_count ONCE per cold start in "stats" prefs.
    val launches = remember(context) {
        context.getSharedPreferences("stats", Context.MODE_PRIVATE).getInt("launch_count", 1).coerceAtLeast(1)
    }

    LaunchedEffect(sessionsFlow.size, activeSessionFlow?.messages?.size, activeSessionFlow?.updatedAt) {
        val targetPeriod = period
        val capturedSettings = settingsState
        val bundle = withContext(Dispatchers.IO) {
            val effectiveSettings = capturedSettings ?: try {
                vm.settings.first()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                AppSettings()
            }
            // Ensure custom model pricing overrides are active before leaderboard & budget calculation
            runCatching { ModelRegistry.setOverrides(effectiveSettings.modelCaps) }
            val sessions = vm.sessionRepo.list()
            val byDay = TreeMap<Long, DayUsage>()
            val byModel = HashMap<String, ModelUsage>()
            var total = 0
            sessions.forEach { s ->
                s.messages.forEach { m ->
                    val hasTokens = m.inputTokens + m.outputTokens > 0L
                    val msgTools = m.toolCalls.size
                    if (!hasTokens && m.role != "user" && msgTools == 0) return@forEach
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
                        toolCalls = day.toolCalls + msgTools,
                    )
                    if (hasTokens) {
                        val modelName = m.model?.takeIf { it.isNotBlank() } ?: "未知"
                        val mu = byModel.getOrPut(modelName) { ModelUsage() }
                        byModel[modelName] = mu.copy(
                            input = mu.input + m.inputTokens,
                            output = mu.output + m.outputTokens,
                            cached = mu.cached + m.cachedTokens,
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
                tools += it.toolCalls
            }
            var peak = 0L
            byDay.values.forEach {
                val t = it.input + it.output
                if (t > peak) peak = t
            }
            val days = ModelLeaderboardAnalyzer.periodDaysForIndex(targetPeriod)
            val now = System.currentTimeMillis()
            val periodStartMs = ModelLeaderboardAnalyzer.localMidnightCutoffMs(days, now).takeIf { it > 0L }
            val report = ModelLeaderboardAnalyzer.analyze(
                sessions = sessions,
                periodDays = days,
                nowMs = now,
                sortBy = LeaderboardSort.USAGE,
                sinceMs = periodStartMs,
            )
            val initialBudget = CostBudgetEvaluator.evaluate(
                sessions = sessions,
                dailyLimitUsd = effectiveSettings.dailyBudgetUsd,
                monthlyLimitUsd = effectiveSettings.monthlyBudgetUsd,
                nowMs = now,
            )
            InitialStatsBundle(
                sessions = sessions,
                stats = FullStats(byDay, byModel, total, sessions.size, inTok, outTok, cacheTok, peak, cur, maxS, tools),
                leaderboard = report,
                budgetStatus = initialBudget,
                settingsSnapshot = effectiveSettings,
            )
        }
        loadedSessions = bundle.sessions
        leaderboardReport = bundle.leaderboard
        leaderboardComputedPeriod = targetPeriod
        budgetStatus = bundle.budgetStatus
        budgetEvalMark = BudgetEvalMark(
            sessionsRef = bundle.sessions,
            dailyBudgetUsd = bundle.settingsSnapshot.dailyBudgetUsd,
            monthlyBudgetUsd = bundle.settingsSnapshot.monthlyBudgetUsd,
            modelCaps = bundle.settingsSnapshot.modelCaps,
        )
        stats = bundle.stats
    }

    LaunchedEffect(loadedSessions, period) {
        if (stats == null || leaderboardComputedPeriod == period) return@LaunchedEffect
        val targetPeriod = period
        leaderboardReport = withContext(Dispatchers.IO) {
            val days = ModelLeaderboardAnalyzer.periodDaysForIndex(targetPeriod)
            val now = System.currentTimeMillis()
            val periodStartMs = ModelLeaderboardAnalyzer.localMidnightCutoffMs(days, now).takeIf { it > 0L }
            ModelLeaderboardAnalyzer.analyze(
                sessions = loadedSessions,
                periodDays = days,
                nowMs = now,
                sortBy = LeaderboardSort.USAGE,
                sinceMs = periodStartMs,
            )
        }
        leaderboardComputedPeriod = targetPeriod
    }

    LaunchedEffect(
        loadedSessions,
        settingsState?.dailyBudgetUsd,
        settingsState?.monthlyBudgetUsd,
        settingsState?.modelCaps,
    ) {
        val currentSettings = settingsState ?: return@LaunchedEffect
        if (stats == null) return@LaunchedEffect
        val prevMark = budgetEvalMark
        if (prevMark?.matches(
                sessions = loadedSessions,
                daily = currentSettings.dailyBudgetUsd,
                monthly = currentSettings.monthlyBudgetUsd,
                caps = currentSettings.modelCaps,
            ) == true
        ) {
            return@LaunchedEffect
        }
        val capsChanged = prevMark != null && prevMark.modelCaps != currentSettings.modelCaps
        val targetPeriod = period
        val (updatedBudget, updatedLeaderboard) = withContext(Dispatchers.IO) {
            runCatching { ModelRegistry.setOverrides(currentSettings.modelCaps) }
            val now = System.currentTimeMillis()
            val evaluated = CostBudgetEvaluator.evaluate(
                sessions = loadedSessions,
                dailyLimitUsd = currentSettings.dailyBudgetUsd,
                monthlyLimitUsd = currentSettings.monthlyBudgetUsd,
                nowMs = now,
            )
            val refreshedLeaderboard = if (capsChanged) {
                val days = ModelLeaderboardAnalyzer.periodDaysForIndex(targetPeriod)
                val periodStartMs = ModelLeaderboardAnalyzer.localMidnightCutoffMs(days, now).takeIf { it > 0L }
                ModelLeaderboardAnalyzer.analyze(
                    sessions = loadedSessions,
                    periodDays = days,
                    nowMs = now,
                    sortBy = LeaderboardSort.USAGE,
                    sinceMs = periodStartMs,
                )
            } else {
                null
            }
            evaluated to refreshedLeaderboard
        }
        budgetStatus = updatedBudget
        if (updatedLeaderboard != null && period == targetPeriod) {
            leaderboardReport = updatedLeaderboard
        }
        budgetEvalMark = BudgetEvalMark(
            sessionsRef = loadedSessions,
            dailyBudgetUsd = currentSettings.dailyBudgetUsd,
            monthlyBudgetUsd = currentSettings.monthlyBudgetUsd,
            modelCaps = currentSettings.modelCaps,
        )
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
        val fTools = filtered.values.sumOf { it.toolCalls }
        val fCost = run {
            val ratio = if (st.totalTokens > 0) (fIn + fOut).toDouble() / st.totalTokens else 0.0
            st.byModel.entries.sumOf { (model, u) ->
                ModelPricing.estimateCostUsd(model, u.input, u.cached, u.output) * ratio
            }
        }
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        // High-contrast theme-aware KPI & chart colors (>= 4.8:1 in both Light and Dark/AMOLED, #70 P1 #18)
        val inputAccent = if (isDark) Color(0xFF7CACF8) else Color(0xFF1A56DB)
        val cachedAccent = if (isDark) Color(0xFFD4D44E) else Color(0xFF5F6B00)
        val outputAccent = if (isDark) Color(0xFFFFB04C) else Color(0xFFB35300)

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
                        StatSmall("工具调用", "$fTools")
                        StatSmall("缓存命中", if (fIn > 0) "${fCached * 100 / fIn}%" else "-")
                    }
                    if (fCost > 0.0) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "周期费用 ≈ ${ModelPricing.formatCost(fCost)}（按公开价目估算）",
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
                        Text(fmtTok(fCached), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = cachedAccent)
                    }
                }
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("周期输出", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmtTok(fOut), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = outputAccent)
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

            // W15 费用预算守护（日/月预算上限 + 实时参考消耗进度 + 设置弹窗）
            val currentBudget = budgetStatus ?: CostBudgetStatus(
                dailySpentUsd = 0.0,
                dailyLimitUsd = 0.0,
                monthlySpentUsd = 0.0,
                monthlyLimitUsd = 0.0,
                dailyRatio = 0f,
                monthlyRatio = 0f,
                level = CostBudgetLevel.OFF,
                summaryText = "",
            )
            CostBudgetCard(
                status = currentBudget,
                onUpdateBudgets = { d, m -> vm.updateCostBudgets(d, m) },
            )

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
                                Box(Modifier.weight(fresh.toFloat()).fillMaxHeight().background(inputAccent))
                            }
                            if (fCached > 0L) {
                                Box(Modifier.weight(fCached.toFloat()).fillMaxHeight().background(cachedAccent))
                            }
                            if (fOut > 0L) {
                                Box(Modifier.weight(fOut.toFloat()).fillMaxHeight().background(outputAccent))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            LegendDot(inputAccent, "未缓存输入 ${fmtTok(fresh)}")
                            LegendDot(cachedAccent, "缓存读取 ${fmtTok(fCached)}")
                            LegendDot(outputAccent, "输出 ${fmtTok(fOut)}")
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
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f)
                    }
                    val futureCellColor = if (isDark) {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
                    } else {
                        emptyCellColor.copy(alpha = 0.30f)
                    }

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

            // W8-3 模型性能排行榜（综合 / 速度 / 首包 / 缓存 / 费用）
            val currentLeaderboard = leaderboardReport ?: ModelLeaderboardAnalyzer.analyze(
                sessions = emptyList(),
                periodDays = ModelLeaderboardAnalyzer.periodDaysForIndex(period),
                sortBy = sortBy,
            )
            ModelLeaderboardCard(
                report = currentLeaderboard,
                sortBy = sortBy,
                onSortChange = { sortBy = it },
            )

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
