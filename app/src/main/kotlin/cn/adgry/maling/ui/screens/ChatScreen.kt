package cn.adgry.maling.ui.screens

import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dvr
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Toc
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.agent.ApprovalRequest
import cn.adgry.maling.agent.ArenaSlotConfig
import cn.adgry.maling.agent.ContextBudgetAnalyzer
import cn.adgry.maling.agent.ContextBudgetReport
import cn.adgry.maling.agent.MemoryCandidate
import cn.adgry.maling.agent.PromptEnhanceMode
import cn.adgry.maling.agent.ToolsetProfiles
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.CharacterCard
import cn.adgry.maling.data.CharacterRepo
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.FileCheckpoint
import cn.adgry.maling.data.MemoryEntry
import cn.adgry.maling.data.MemoryRepo
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.MessageVersionHelper
import cn.adgry.maling.data.ProjectSpace
import cn.adgry.maling.data.PromptTemplate
import cn.adgry.maling.data.PromptVariableEngine
import cn.adgry.maling.data.SkillRepo
import cn.adgry.maling.data.TerminalFeed
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.data.WorkspaceRepo
import cn.adgry.maling.m3l.CodeBlockContent
import cn.adgry.maling.m3l.CodeThemeHolder
import cn.adgry.maling.m3l.LocalCodeBlockDark
import cn.adgry.maling.m3l.LocalCodeBlockHeader
import cn.adgry.maling.m3l.LocalCodeTheme
import cn.adgry.maling.m3l.LocalMarkdownRendererTheme
import cn.adgry.maling.m3l.LocalMarkdownTableAction
import cn.adgry.maling.m3l.MarkdownRendererTheme
import cn.adgry.maling.m3l.MixedMarkdownLatex
import cn.adgry.maling.preview.ArtifactExtractor
import cn.adgry.maling.preview.ArtifactKind
import cn.adgry.maling.preview.ChatArtifact
import cn.adgry.maling.preview.DiagramPreviewRenderer
import cn.adgry.maling.preview.WorkspaceFileDetector
import cn.adgry.maling.preview.WorkspaceWebInterceptor
import cn.adgry.maling.provider.ModelKind
import cn.adgry.maling.provider.ModelMeta
import cn.adgry.maling.provider.ModelRegistry
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.ui.components.ArtifactStudioDialog
import cn.adgry.maling.ui.components.AssistantPresetSheet
import cn.adgry.maling.ui.components.BookmarksSheet
import cn.adgry.maling.ui.components.ChatAttachment
import cn.adgry.maling.ui.components.ChatExportSheet
import cn.adgry.maling.ui.components.ChatRenderItem
import cn.adgry.maling.ui.components.CheckpointDiffDialog
import cn.adgry.maling.ui.components.CheckpointHistorySheet
import cn.adgry.maling.ui.components.ClaudeArtifactCard
import cn.adgry.maling.ui.components.ClaudeAssistantActionBar
import cn.adgry.maling.ui.components.ClaudeDialogTitle
import cn.adgry.maling.ui.components.ClaudeFilterChip
import cn.adgry.maling.ui.components.ClaudeFollowUpChipsRow
import cn.adgry.maling.ui.components.ClaudeSearchPill
import cn.adgry.maling.ui.components.ClaudeStarburstMark
import cn.adgry.maling.ui.components.ClaudeThoughtTimeline
import cn.adgry.maling.ui.components.ClaudeTurnFileDigestBar
import cn.adgry.maling.ui.components.ClaudeUserBranchBar
import cn.adgry.maling.ui.components.ClaudeWebSourcesStrip
import cn.adgry.maling.ui.components.ClaudeWorkspaceFileChips
import cn.adgry.maling.ui.components.CodeFullscreenDialog
import cn.adgry.maling.ui.components.CodeRunResultSheet
import cn.adgry.maling.ui.components.ComposerAutocompletePopup
import cn.adgry.maling.ui.components.ContextInspectorSheet
import cn.adgry.maling.ui.components.CostBudgetAlertBanner
import cn.adgry.maling.ui.components.DiagramPreviewDialog
import cn.adgry.maling.ui.components.FilePreviewDialog
import cn.adgry.maling.ui.components.FollowUpSuggestionEngine
import cn.adgry.maling.ui.components.ImageAnnotateDialog
import cn.adgry.maling.ui.components.InputBar
import cn.adgry.maling.ui.components.KnowledgeBaseSheet
import cn.adgry.maling.ui.components.MemoryExtractSheet
import cn.adgry.maling.ui.components.MessageContextBadges
import cn.adgry.maling.ui.components.MessageSelectionBatchBar
import cn.adgry.maling.ui.components.MessageVersionBar
import cn.adgry.maling.ui.components.ModelArenaCard
import cn.adgry.maling.ui.components.ModelLogo
import cn.adgry.maling.ui.components.PinnedFilesPickerSheet
import cn.adgry.maling.ui.components.ProcessStep
import cn.adgry.maling.ui.components.ProjectHubSheet
import cn.adgry.maling.ui.components.PromptEnhanceUndoChip
import cn.adgry.maling.ui.components.PromptVariableFillDialog
import cn.adgry.maling.ui.components.QueuedPromptStrip
import cn.adgry.maling.ui.components.ReplyDiffDialog
import cn.adgry.maling.ui.components.SelectTextSheet
import cn.adgry.maling.ui.components.SessionDrawerContent
import cn.adgry.maling.ui.components.SessionOutlineSheet
import cn.adgry.maling.ui.components.SlashCommandItem
import cn.adgry.maling.ui.components.TableFullscreenDialog
import cn.adgry.maling.ui.components.TurnFileDigest
import cn.adgry.maling.ui.components.UniversalSearchDialog
import cn.adgry.maling.ui.components.ToolsetProfilePicker
import cn.adgry.maling.ui.components.UserBubble
import cn.adgry.maling.ui.components.WorkflowMacrosSheet
import cn.adgry.maling.ui.components.WorkflowRunHudBanner
import cn.adgry.maling.ui.components.buildTurnFileDigest
import cn.adgry.maling.ui.components.claudeSheetContainerColor
import cn.adgry.maling.ui.components.extractTurnWebSources
import cn.adgry.maling.ui.components.groupMessagesForDisplay
import cn.adgry.maling.ui.components.stripMarkdownSnippet
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.ChatDraftBridge
import cn.adgry.maling.util.CostBudgetEvaluator
import cn.adgry.maling.util.CostBudgetLevel
import cn.adgry.maling.util.CrashHandler
import cn.adgry.maling.util.Haptics
import cn.adgry.maling.util.ModelPricing
import cn.adgry.maling.util.TtsPreferencesHelper
import cn.adgry.maling.util.TtsSpeaker
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val Mono: FontFamily
    @Composable get() = LocalCodeFontFamily.current
private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

private val BUILTIN_PROMPT_TEMPLATES = listOf(
    PromptTemplate(
        id = "builtin_code_review",
        title = "代码审查",
        category = "开发",
        content = "请审查以下代码，重点指出潜在 Bug、并发安全、边界条件与性能隐患，并给出最小化修复建议：\n",
    ),
    PromptTemplate(
        id = "builtin_deep_analysis",
        title = "深度分析",
        category = "通用",
        content = "请从第一性原理出发，系统分析以下问题的核心矛盾、关键变量、可行方案及利弊权衡：\n",
    ),
    PromptTemplate(
        id = "builtin_translate_polish",
        title = "翻译润色",
        category = "写作",
        content = "请将以下内容翻译为地道、流畅的中文/英文，准确保留专业术语并提升表达清晰度：\n",
    ),
    PromptTemplate(
        id = "builtin_meeting_notes",
        title = "会议纪要",
        category = "办公",
        content = "请将以下内容整理为结构化会议纪要，包含：核心结论、待办事项（负责人与截止时间）、风险与后续跟进：\n",
    ),
    PromptTemplate(
        id = "builtin_bug_triage",
        title = "Bug 排查",
        category = "开发",
        content = "请结合以下报错信息与上下文，定位根本原因、解释触发链路，并给出可验证的修复方案：\n",
    ),
    PromptTemplate(
        id = "builtin_summary",
        title = "要点总结",
        category = "通用",
        content = "请用一句话总结核心主旨，并提炼不超过 5 条关键要点：\n",
    ),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    val session by vm.activeSession.collectAsState()
    val sessions by vm.sessions.collectAsState()
    val settings by vm.settings.collectAsState(initial = AppSettings())
    val isRunning by vm.isRunning.collectAsState()
    val activeRunningSessionId by vm.activeRunningSessionId.collectAsState()
    val pendingApproval by vm.pendingApproval.collectAsState()
    val pendingDraft by ChatDraftBridge.pending.collectAsState()
    val lastRunFailure by vm.lastRunFailure.collectAsState()
    val queuedPromptsBySession by vm.queuedPromptsBySession.collectAsState()
    val isEnhancingPrompt by vm.isEnhancingPrompt.collectAsState()
    val isExtractingMemory by vm.isExtractingMemory.collectAsState()
    var selectedEnhanceMode by remember { mutableStateOf(PromptEnhanceMode.POLISH) }
    var preEnhanceDraft by remember(session?.id) { mutableStateOf<Pair<String, String>?>(null) }
    var selectionMode by remember(session?.id) { mutableStateOf(false) }
    var selectedMsgIds by remember(session?.id) { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var exportCustomSession by remember { mutableStateOf<ChatSession?>(null) }
    var showMemoryExtractSheet by remember { mutableStateOf(false) }
    var memoryExtractCandidates by remember { mutableStateOf<List<MemoryCandidate>>(emptyList()) }
    var memoryExtractError by remember { mutableStateOf<String?>(null) }
    var memoryExtractSourceMsgs by remember { mutableStateOf<List<Message>>(emptyList()) }
    var isSavingMemories by remember { mutableStateOf(false) }
    fun launchMemoryExtraction(targetMessages: List<Message>) {
        val meaningful = targetMessages.filter {
            (it.role == "user" || it.role == "assistant") && it.content.isNotBlank()
        }
        if (meaningful.isEmpty()) {
            vm.toast.value = "暂无可供提取记忆的对话内容"
            return
        }
        val reqSessionId = session?.id
        memoryExtractSourceMsgs = meaningful
        memoryExtractCandidates = emptyList()
        memoryExtractError = null
        isSavingMemories = false
        showMemoryExtractSheet = true
        vm.extractMemoriesFromMessages(meaningful) { res ->
            if (!showMemoryExtractSheet || session?.id != reqSessionId) return@extractMemoriesFromMessages
            res.onSuccess { list ->
                memoryExtractCandidates = list
                memoryExtractError = null
            }.onFailure { err ->
                if (err !is CancellationException) {
                    memoryExtractError = err.message ?: "提取长期记忆失败，请稍后重试"
                }
            }
        }
    }
    fun exitSelectionMode() {
        selectionMode = false
        selectedMsgIds = emptySet()
        showBatchDeleteConfirm = false
    }
    val retryStatus by vm.retryStatus.collectAsState()
    val checkpoints by vm.checkpoints.collectAsState()
    val arenaState by vm.arenaState.collectAsState()
    val pendingScrollTarget by vm.pendingScrollTarget.collectAsState()
    val assistantPresets by vm.assistantPresets.collectAsState()
    val workflowMacros by vm.workflowMacros.collectAsState()
    val workflowRunState by vm.workflowRunState.collectAsState()
    val bookmarks by vm.bookmarks.collectAsState()
    val costBudgetStatus by vm.costBudgetStatus.collectAsState()
    val ragStats by vm.ragStats.collectAsState()
    val ragIndexing by vm.ragIndexing.collectAsState()

    LaunchedEffect(settings.theme.codeTheme) {
        CodeThemeHolder.current = settings.theme.codeTheme
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val listState = rememberLazyListState()
    val searchFocusRequester = remember { FocusRequester() }

    var input by remember { mutableStateOf("") }
    var attachments by remember { mutableStateOf<List<ChatAttachment>>(emptyList()) }
    var draftLoadedSessionId by remember { mutableStateOf<String?>(null) }
    var draftSessionIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var bridgeOverrideSessionId by remember { mutableStateOf<String?>(null) }
    var bridgeOverrideSeq by remember { mutableIntStateOf(0) }

    var showReasoningBar by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var regenModelTargetMsgId by remember { mutableStateOf<String?>(null) }
    var showCharacters by remember { mutableStateOf(false) }
    var showAssistantPresets by remember { mutableStateOf(false) }
    var showWorkflowSheet by remember { mutableStateOf(false) }
    var showProjectHub by remember { mutableStateOf(false) }
    var projectHubTarget by remember { mutableStateOf<ProjectSpace?>(null) }
    var projectHubStartInCreate by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var dismissedBudgetDateKey by rememberSaveable { mutableStateOf("") }
    var fullscreenCodeTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var fullscreenTableTarget by remember { mutableStateOf<Pair<List<String>, List<List<String>>>?>(null) }
    var adHocArtifactList by remember { mutableStateOf<List<ChatArtifact>?>(null) }
    var replyDiffTarget by remember { mutableStateOf<ReplyDiffTarget?>(null) }
    var showTemplates by remember { mutableStateOf(false) }
    var showSessionSettings by remember { mutableStateOf(false) }
    var showOutline by remember { mutableStateOf(false) }
    var showContextInspector by remember { mutableStateOf(false) }
    var showCheckpointSheet by remember { mutableStateOf(false) }
    var inspectingCheckpoint by remember { mutableStateOf<Triple<FileCheckpoint, String, String>?>(null) }
    var annotatingAttachment by remember { mutableStateOf<ChatAttachment?>(null) }
    var showInChatSearch by remember { mutableStateOf(false) }
    var inChatQuery by remember { mutableStateOf("") }
    var activeMatchIdx by remember { mutableIntStateOf(0) }

    var crashReport by remember { mutableStateOf<String?>(null) }
    var selectedMsg by remember { mutableStateOf<Message?>(null) }
    var selectedTurn by remember { mutableStateOf<ChatRenderItem.AssistantTurn?>(null) }
    fun openMessageActionSheet(msg: Message, turn: ChatRenderItem.AssistantTurn? = null) {
        keyboardController?.hide()
        focusManager.clearFocus()
        selectedTurn = turn
        selectedMsg = msg
    }
    var editingMsg by remember { mutableStateOf<Message?>(null) }
    var selectTextContent by remember { mutableStateOf<String?>(null) }
    var previewHtml by remember { mutableStateOf<String?>(null) }
    var previewDiagram by remember { mutableStateOf<Pair<String, String>?>(null) }
    var runCodeTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var previewFile by remember { mutableStateOf<File?>(null) }
    var pendingCameraPath by rememberSaveable { mutableStateOf<String?>(null) }

    var renamingSession by remember { mutableStateOf<ChatSession?>(null) }
    var deletingSession by remember { mutableStateOf<ChatSession?>(null) }
    var deletedSessionsForUndo by remember { mutableStateOf<List<ChatSession>>(emptyList()) }

    var showArenaPicker by remember { mutableStateOf(false) }
    var arenaPrefillPrompt by remember { mutableStateOf("") }
    var showUniversalSearch by remember { mutableStateOf(false) }
    var highlightedJumpMsgId by remember { mutableStateOf<String?>(null) }
    var showExportSheet by remember { mutableStateOf(false) }
    var exportSingleMsg by remember { mutableStateOf<Message?>(null) }
    var showPinnedFilesPicker by remember { mutableStateOf(false) }
    var showKnowledgeBase by remember { mutableStateOf(false) }
    var showArtifactStudio by remember { mutableStateOf(false) }
    var selectedArtifactId by remember { mutableStateOf<String?>(null) }
    var reopenInspectorAfterPinnedPicker by remember { mutableStateOf(false) }
    var pendingPromptFill by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }
    var drawerQuery by rememberSaveable { mutableStateOf("") }
    var drawerFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var drawerTag by rememberSaveable { mutableStateOf<String?>(null) }
    var drawerPinnedOnly by rememberSaveable { mutableStateOf(false) }
    var drawerBatchMode by remember { mutableStateOf(false) }
    var batchExportBusy by remember { mutableStateOf(false) }
    var userStoppedActiveRun by remember { mutableStateOf(false) }

    val wsRoot = remember(settings.workspaceDir) {
        val custom = settings.workspaceDir.trim()
        if (custom.isNotEmpty()) File(custom) else vm.workspaceRepo.root
    }

    // 原生 TTS 朗读器（随页面销毁释放，并透传初始化/朗读错误提示）
    val ttsSpeaker = remember(context) {
        TtsSpeaker(context) { err -> vm.toast.value = err }
    }
    val speakingMsgId by ttsSpeaker.speakingMsgId.collectAsState()
    val speechRate by ttsSpeaker.speechRate.collectAsState()
    DisposableEffect(ttsSpeaker) {
        onDispose { ttsSpeaker.shutdown() }
    }
    LaunchedEffect(session?.id) {
        ttsSpeaker.stop()
    }
    LaunchedEffect(settings.ttsSpeechRate) {
        ttsSpeaker.setRate(TtsPreferencesHelper.clampRate(settings.ttsSpeechRate))
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var isScreenResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isScreenResumed = true
                Lifecycle.Event.ON_PAUSE -> isScreenResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // W4-8 / W20 生命周期里程碑触觉反馈（待审批到达 null -> non-null / 回复完成 true -> false / 失败错误）
    var prevRunning by remember { mutableStateOf(isRunning) }
    LaunchedEffect(isRunning) {
        if (prevRunning && !isRunning && lastRunFailure == null) {
            Haptics.confirm(view)
        }
        prevRunning = isRunning
    }
    var prevApprovalId by remember { mutableStateOf(pendingApproval?.first?.toolCall?.id) }
    val curApprovalId = pendingApproval?.first?.toolCall?.id
    LaunchedEffect(curApprovalId) {
        if (curApprovalId != null && curApprovalId != prevApprovalId) {
            Haptics.longPress(view)
        }
        prevApprovalId = curApprovalId
    }
    LaunchedEffect(lastRunFailure?.sessionId, lastRunFailure?.reason) {
        if (lastRunFailure != null) Haptics.reject(view)
    }

    // 异步加载技能列表与草稿索引
    val installedSkills by produceState<List<SkillRepo.Skill>>(initialValue = emptyList(), context) {
        value = withContext(Dispatchers.IO) {
            runCatching { SkillRepo(context).list() }.getOrDefault(emptyList())
        }
    }
    LaunchedEffect(drawerState.isOpen, drawerState.targetValue) {
        if (drawerState.isOpen || drawerState.targetValue == DrawerValue.Open) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            draftSessionIds = withContext(Dispatchers.IO) {
                runCatching { vm.draftRepo.draftSessionIds() }.getOrDefault(emptySet())
            }
        } else {
            drawerBatchMode = false
        }
    }

    // W4-7 每会话草稿自动加载与 400ms 防抖自动持久化（避免覆盖正在入队的分享/发到对话负载）
    LaunchedEffect(session?.id) {
        vm.cancelEnhancePrompt()
        vm.cancelExtractMemories()
        showMemoryExtractSheet = false
        val sid = session?.id ?: return@LaunchedEffect
        val startSeq = bridgeOverrideSeq
        val matchedBridge = ChatDraftBridge.pending.value != null ||
            bridgeOverrideSessionId == sid ||
            bridgeOverrideSessionId == "new"
        val loaded = withContext(Dispatchers.IO) { runCatching { vm.draftRepo.load(sid) }.getOrNull() }
        val bridgeIntervened = matchedBridge ||
            bridgeOverrideSeq != startSeq ||
            bridgeOverrideSessionId == sid ||
            bridgeOverrideSessionId == "new" ||
            ChatDraftBridge.pending.value != null
        if (!bridgeIntervened) {
            input = loaded?.text.orEmpty()
            val resolvedAtt = if (loaded != null && loaded.attachedRelPaths.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    loaded.attachedRelPaths.mapNotNull { rel ->
                        val f = vm.workspaceRepo.resolve(rel)
                        if (f.exists() && f.isFile) {
                            ChatAttachment(
                                label = f.name,
                                relPath = rel,
                                file = f,
                                isImage = f.extension.lowercase() in IMAGE_EXTENSIONS,
                            )
                        } else null
                    }
                }
            } else {
                emptyList()
            }
            attachments = resolvedAtt
            if (bridgeOverrideSessionId != null) {
                bridgeOverrideSessionId = null
            }
        } else if (ChatDraftBridge.pending.value == null &&
            (bridgeOverrideSessionId == sid || bridgeOverrideSessionId == "new")
        ) {
            bridgeOverrideSessionId = null
        }
        draftLoadedSessionId = sid
    }

    LaunchedEffect(draftLoadedSessionId, input, attachments) {
        val sid = session?.id ?: return@LaunchedEffect
        if (draftLoadedSessionId != sid) return@LaunchedEffect
        delay(400L)
        val rels = attachments.map { it.relPath }
        val updatedIds = withContext(Dispatchers.IO) {
            runCatching {
                if (input.isBlank() && rels.isEmpty()) vm.draftRepo.clear(sid)
                else vm.draftRepo.save(sid, input, rels)
                vm.draftRepo.draftSessionIds()
            }.getOrDefault(draftSessionIds)
        }
        draftSessionIds = updatedIds
    }

    // #41 P2 #9：打开页内搜索条时自动聚焦并唤起输入法
    LaunchedEffect(showInChatSearch) {
        if (showInChatSearch) {
            delay(80L)
            runCatching {
                searchFocusRequester.requestFocus()
                keyboardController?.show()
            }
        }
    }

    // 删除会话（单项或批量）Undo 提示 6 秒后自动消失
    LaunchedEffect(deletedSessionsForUndo) {
        if (deletedSessionsForUndo.isNotEmpty()) {
            delay(6000L)
            deletedSessionsForUndo = emptyList()
        }
    }

    // 通用导入 helper（全部在 IO 线程执行）
    fun importExternalUri(uri: Uri) {
        scope.launch {
            val res = withContext(Dispatchers.IO) { vm.workspaceRepo.import(uri) }
            res.onSuccess { entry ->
                val isImg = entry.file.extension.lowercase() in IMAGE_EXTENSIONS
                val item = ChatAttachment(
                    label = entry.name,
                    relPath = entry.relativePath,
                    file = entry.file,
                    isImage = isImg,
                )
                attachments = (attachments.filterNot { it.relPath == item.relPath } + item)
                Haptics.confirm(view)
                vm.toast.value = "已添加附件：${entry.name}"
            }.onFailure { err ->
                Haptics.reject(view)
                vm.toast.value = "导入附件失败：${err.message ?: "无法读取文件"}"
            }
        }
    }

    // W4-5 零权限系统相机拍照（TakePicture + FileProvider，无需 CAMERA 权限）
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val tmpPhoto = pendingCameraPath?.let { File(it) }
        pendingCameraPath = null
        if (captured && tmpPhoto != null && tmpPhoto.exists() && tmpPhoto.length() > 0L) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        val dest = File(vm.workspaceRepo.root, "camera_$stamp.jpg")
                        tmpPhoto.copyTo(dest, overwrite = true)
                        tmpPhoto.delete()
                        ChatAttachment(
                            label = dest.name,
                            relPath = dest.relativeTo(vm.workspaceRepo.root).invariantSeparatorsPath,
                            file = dest,
                            isImage = true,
                        )
                    }
                }
                res.onSuccess { att ->
                    attachments = (attachments.filterNot { it.relPath == att.relPath } + att)
                    Haptics.confirm(view)
                    vm.toast.value = "已添加拍照图片：${att.label}"
                }.onFailure { err ->
                    Haptics.reject(view)
                    vm.toast.value = "保存照片失败：${err.message}"
                }
            }
        } else {
            tmpPhoto?.delete()
        }
    }

    val fileAttachPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) importExternalUri(uri)
    }
    val imageAttachPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) importExternalUri(uri)
    }

    // W4-5 & W4-6 共享零权限相机拍照入口（+ 附件菜单与桌面快捷方式共用）
    fun launchCameraCapture() {
        scope.launch {
            val prepared = withContext(Dispatchers.IO) {
                runCatching {
                    val shareDir = File(context.cacheDir, "preview_share").apply { mkdirs() }
                    val tmp = File(shareDir, "cam_${System.currentTimeMillis()}.jpg")
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", tmp)
                    tmp to uri
                }.getOrNull()
            }
            if (prepared != null) {
                pendingCameraPath = prepared.first.absolutePath
                runCatching { cameraLauncher.launch(prepared.second) }
                    .onFailure { err ->
                        prepared.first.delete()
                        pendingCameraPath = null
                        vm.toast.value = "无法启动系统相机：${err.message}"
                    }
            } else {
                vm.toast.value = "无法准备临时拍照文件"
            }
        }
    }

    // W4-6 引用回复辅助：提取干净摘要并以 Markdown 引用块插入输入框
    fun quoteMessageIntoComposer(raw: String) {
        val snippet = stripMarkdownSnippet(raw, maxLen = 180)
        if (snippet.isBlank()) {
            vm.toast.value = "该消息无可引用的文本"
            return
        }
        val quoteBlock = "> $snippet\n\n"
        input = if (input.isBlank()) quoteBlock else "$quoteBlock$input"
        Haptics.tick(view)
    }

    // 统一发送入口：校验忙碌态/命令/提供商；仅在清空输入栏模式（clearComposer）下清掉已有草稿
    fun submitCurrentDraft(
        overrideText: String? = null,
        overrideAttachments: List<ChatAttachment>? = null,
        clearComposer: Boolean = (overrideText == null),
        oneShotReasoningEffort: String? = null,
    ): Boolean {
        val rawText = (overrideText ?: input).trim()
        val curAttachments = overrideAttachments ?: attachments
        if (rawText.isBlank() && curAttachments.isEmpty()) return false
        vm.cancelEnhancePrompt()

        if (isRunning || arenaState?.isRunning == true) {
            Haptics.reject(view)
            vm.toast.value = "当前正在生成中，请先停止"
            return false
        }

        if (rawText.startsWith("/") && curAttachments.isEmpty()) {
            val cmdHead = rawText.trim().substringBefore(" ").lowercase(Locale.ROOT)
            if (cmdHead == "/macro") {
                Haptics.tick(view)
                if (clearComposer) input = ""
                showWorkflowSheet = true
                return true
            }
            if (cmdHead == "/prompt") {
                Haptics.tick(view)
                if (clearComposer) input = ""
                showTemplates = true
                return true
            }
            val handled = SlashCommands.execute(
                vm = vm,
                raw = rawText,
                openModelPicker = { regenModelTargetMsgId = null; showModelPicker = true },
                openStats = { vm.navRequest.value = "stats" },
                context = { context },
                preloadedSkills = installedSkills,
                currentSettings = settings,
            )
            if (handled) {
                Haptics.tick(view)
                if (clearComposer) input = ""
                return true
            }
        }

        if (!SlashCommands.hasAvailableProvider(settings, session)) {
            Haptics.reject(view)
            vm.toast.value = "未配置可用 API 提供商或模型，请先到「提供商」页配置"
            return false
        }

        val mentionTokens = curAttachments.mapNotNull { att ->
            val ref = "@${att.relPath}"
            val nameRef = "@${att.label}"
            if (rawText.contains(ref) || rawText.contains(nameRef)) null else ref
        }
        val finalPayload = buildString {
            if (mentionTokens.isNotEmpty()) {
                append(mentionTokens.joinToString(" "))
                if (rawText.isNotBlank()) append("\n")
            }
            append(rawText)
        }.trim()

        if (finalPayload.isBlank()) return false
        Haptics.tick(view)
        vm.clearLastRunFailure()
        vm.send(finalPayload, oneShotReasoningEffort = oneShotReasoningEffort)
        if (clearComposer) {
            input = ""
            attachments = emptyList()
            preEnhanceDraft = null
            bridgeOverrideSessionId = null
            val sid = session?.id
            if (sid != null) {
                scope.launch {
                    val ids = withContext(Dispatchers.IO) {
                        runCatching {
                            vm.draftRepo.clear(sid)
                            vm.draftRepo.draftSessionIds()
                        }.getOrDefault(draftSessionIds - sid)
                    }
                    draftSessionIds = ids
                }
            }
        }
        return true
    }

    // 消费来自系统分享 / 划词菜单 / 工作区「发到对话」的草稿负载
    LaunchedEffect(pendingDraft?.id) {
        if (pendingDraft == null) return@LaunchedEffect
        val payload = ChatDraftBridge.consume() ?: return@LaunchedEffect
        val hasDraftContent = payload.text.isNotBlank() ||
            payload.fileRelPaths.isNotEmpty() ||
            payload.externalUris.isNotEmpty()
        if (hasDraftContent) {
            bridgeOverrideSessionId = session?.id ?: "new"
            bridgeOverrideSeq++
        }
        val imported = mutableListOf<ChatAttachment>()
        var failCount = 0

        if (payload.externalUris.isNotEmpty() || payload.fileRelPaths.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                for (uriStr in payload.externalUris) {
                    val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: continue
                    vm.workspaceRepo.import(uri).onSuccess { entry ->
                        val isImg = entry.file.extension.lowercase() in IMAGE_EXTENSIONS
                        imported += ChatAttachment(
                            label = entry.name,
                            relPath = entry.relativePath,
                            file = entry.file,
                            isImage = isImg,
                        )
                    }.onFailure { failCount++ }
                }
                for (rel in payload.fileRelPaths) {
                    val f = vm.workspaceRepo.resolve(rel)
                    if (f.exists() && f.isFile) {
                        val isImg = f.extension.lowercase() in IMAGE_EXTENSIONS
                        imported += ChatAttachment(
                            label = f.name,
                            relPath = rel,
                            file = f,
                            isImage = isImg,
                        )
                    }
                }
            }
        }

        val mergedAtt = if (imported.isNotEmpty()) {
            val map = LinkedHashMap<String, ChatAttachment>()
            attachments.forEach { map[it.relPath] = it }
            imported.forEach { map[it.relPath] = it }
            map.values.toList()
        } else {
            attachments
        }
        attachments = mergedAtt

        val nextText = if (payload.text.isNotBlank()) {
            if (input.isBlank()) payload.text else "$input\n${payload.text}"
        } else {
            input
        }
        input = nextText

        when {
            imported.isNotEmpty() && failCount > 0 ->
                vm.toast.value = "已接收 ${imported.size} 个文件，${failCount} 个导入失败"
            imported.isNotEmpty() && payload.text.isBlank() ->
                vm.toast.value = "已接收 ${imported.size} 个分享文件"
            failCount > 0 ->
                vm.toast.value = "有 $failCount 个分享文件无法读取"
        }

        if (payload.openCamera) {
            launchCameraCapture()
        }

        if (payload.autoSend && (nextText.isNotBlank() || mergedAtt.isNotEmpty())) {
            submitCurrentDraft(nextText, mergedAtt, clearComposer = true)
        }
    }

    LaunchedEffect(Unit) {
        crashReport = withContext(Dispatchers.IO) { CrashHandler.latestReport(context) }
    }

    val sessionKey = session?.id ?: "new"
    var forceExpandedTimelineLeadId by remember(sessionKey) { mutableStateOf<String?>(null) }
    val isSlashAutocomplete = input.startsWith("/") && input.length <= 40 && !input.contains(" ") && !input.contains("\n")
    val atMatch = remember(input) { Regex("(?:^|\\s)@([^\\s@]*)$").find(input) }
    val activeAutocompleteToken = when {
        isSlashAutocomplete -> input
        atMatch != null -> "@${atMatch.groupValues[1]}@${atMatch.range.first}"
        else -> null
    }
    var dismissedAutocompleteToken by remember(sessionKey) { mutableStateOf<String?>(null) }
    LaunchedEffect(activeAutocompleteToken) {
        if (activeAutocompleteToken != dismissedAutocompleteToken) {
            dismissedAutocompleteToken = null
        }
    }
    val showAutocompletePopup = activeAutocompleteToken != null && dismissedAutocompleteToken != activeAutocompleteToken

    // Android 16 系统返回键分级拦截（抽屉 > 页内搜索 > 自动补全浮层 > 推理栏）
    BackHandler(enabled = showReasoningBar) { showReasoningBar = false }
    BackHandler(enabled = showAutocompletePopup) {
        dismissedAutocompleteToken = activeAutocompleteToken
    }
    BackHandler(enabled = showInChatSearch) {
        showInChatSearch = false
        inChatQuery = ""
        forceExpandedTimelineLeadId = null
    }
    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }
    BackHandler(enabled = selectionMode) {
        exitSelectionMode()
    }

    val messages = session?.messages ?: emptyList()
    LaunchedEffect(messages, selectionMode) {
        if (selectionMode) {
            if (messages.isEmpty()) {
                exitSelectionMode()
            } else {
                val validIds = messages.map { it.id }.toSet()
                val pruned = selectedMsgIds.intersect(validIds)
                if (pruned.size != selectedMsgIds.size) {
                    selectedMsgIds = pruned
                }
            }
        }
    }
    val activeArena = arenaState?.takeIf { session == null || it.sessionId == session?.id }
    val isArenaRunning = activeArena?.isRunning == true
    val isBusy = isRunning || isArenaRunning || workflowRunState.isRunning
    val toolResults = remember(messages) {
        messages.filter { it.role == "tool" && it.toolCallId != null }.associateBy { it.toolCallId!! }
    }
    val isCurrentSessionRunning = isRunning &&
        activeRunningSessionId != null &&
        activeRunningSessionId == session?.id
    val renderItems = remember(messages, toolResults, session?.contextBoundaryMsgId, isCurrentSessionRunning) {
        groupMessagesForDisplay(
            messages = messages,
            toolResults = toolResults,
            contextBoundaryMsgId = session?.contextBoundaryMsgId,
            isSessionRunning = isCurrentSessionRunning,
        )
    }
    val bottomAnchorIndex = renderItems.size + (if (activeArena != null) 1 else 0)
    val selectedTurnCount = remember(renderItems, selectedMsgIds) {
        renderItems.count { item ->
            when (item) {
                is ChatRenderItem.UserTurn -> item.message.id in selectedMsgIds
                is ChatRenderItem.AssistantTurn -> item.allMessageIds.any { it in selectedMsgIds }
            }
        }
    }

    fun openVersionDiffFor(target: Message) {
        val choices = target.versions.mapIndexed { i, v ->
            val text = if (i == target.activeVersionIndex) target.content else v.content
            val label = "v${i + 1} · ${v.model.substringAfterLast('/').ifBlank { "AI" }}"
            label to text
        }
        if (choices.size >= 2) {
            val curIdx = target.activeVersionIndex.coerceIn(0, choices.lastIndex)
            val otherIdx = if (curIdx > 0) curIdx - 1 else 1
            val leftIdx = minOf(otherIdx, curIdx)
            val rightIdx = maxOf(otherIdx, curIdx)
            replyDiffTarget = ReplyDiffTarget(
                title = "回复版本对比",
                leftLabel = choices[leftIdx].first,
                leftText = choices[leftIdx].second,
                rightLabel = choices[rightIdx].first,
                rightText = choices[rightIdx].second,
                versionChoices = choices,
                initialLeftIndex = leftIdx,
                initialRightIndex = rightIdx,
            )
        }
    }

    LaunchedEffect(messages, speakingMsgId) {
        val spokenId = speakingMsgId ?: return@LaunchedEffect
        if (messages.none { it.id == spokenId }) {
            ttsSpeaker.stop()
        }
    }

    // W8-5 / W9 严格按当前会话「运行中 -> 正常完成」边沿触发自动朗读：
    // 切换历史会话、删除/回退暴露旧消息、主动停止、中断报错、或后台完成均静默推进游标绝不误播
    val latestAssistantMsg = messages.lastOrNull { it.role == "assistant" }
    val latestAssistantSig = latestAssistantMsg?.let {
        Triple(it.id, it.content.length, it.thinking?.length ?: 0)
    }
    var lastAutoReadMsgId by remember(session?.id) {
        val freshShell = isRunning && latestAssistantMsg != null &&
            latestAssistantMsg.totalMs == 0L &&
            latestAssistantMsg.outputTokens == 0L &&
            latestAssistantMsg.content.isEmpty()
        mutableStateOf(if (freshShell) null else TtsPreferencesHelper.initialLastAutoReadId(session))
    }
    var wasThisSessionRunning by remember(session?.id) {
        val freshShell = isRunning && latestAssistantMsg != null &&
            latestAssistantMsg.totalMs == 0L &&
            latestAssistantMsg.outputTokens == 0L &&
            latestAssistantMsg.content.isEmpty()
        mutableStateOf(freshShell)
    }
    var prevMsgCountForAutoRead by remember(session?.id) { mutableIntStateOf(messages.size) }
    var prevAssistantSig by remember(session?.id) { mutableStateOf(latestAssistantSig) }
    var autoReadEdgeTick by remember(session?.id) { mutableIntStateOf(0) }

    val updatedAutoReadEnabled by rememberUpdatedState(settings.ttsAutoReadReplies)
    val updatedIsResumed by rememberUpdatedState(isScreenResumed)
    val updatedIsBusy by rememberUpdatedState(isBusy)
    val updatedLatestAssistant by rememberUpdatedState(latestAssistantMsg)
    val updatedLastRunFailure by rememberUpdatedState(lastRunFailure)
    val updatedSessionId by rememberUpdatedState(session?.id)

    LaunchedEffect(session?.id, isRunning, messages.size, latestAssistantSig) {
        val shrunk = messages.size < prevMsgCountForAutoRead
        val grewOrStreamed = messages.size > prevMsgCountForAutoRead || latestAssistantSig != prevAssistantSig
        prevMsgCountForAutoRead = messages.size
        prevAssistantSig = latestAssistantSig

        when {
            shrunk -> {
                // 删除或回退消息：静默更新游标，绝不朗读被暴露出的历史回复
                wasThisSessionRunning = false
                userStoppedActiveRun = false
                lastAutoReadMsgId = latestAssistantMsg?.id
            }
            isRunning -> {
                if (grewOrStreamed) {
                    wasThisSessionRunning = true
                    userStoppedActiveRun = false
                }
            }
            wasThisSessionRunning -> {
                // 仅捕获当前浏览会话从 running -> idle 的完成边沿
                wasThisSessionRunning = false
                autoReadEdgeTick++
            }
            else -> {
                // 非运行态下的静默变更（如编辑/恢复）仅推进游标不播报
                lastAutoReadMsgId = latestAssistantMsg?.id
            }
        }
    }

    LaunchedEffect(session?.id, autoReadEdgeTick) {
        if (autoReadEdgeTick <= 0) return@LaunchedEffect
        // 等待 AppViewModel.finally 完成 _lastRunFailure 与最终消息落定，且不被其变更取消
        delay(60L)
        val curLatest = updatedLatestAssistant
        val sid = updatedSessionId
        val failureForThisSession = updatedLastRunFailure?.let { it.sessionId == sid || sid == null } == true
        val hasFailure = userStoppedActiveRun || failureForThisSession
        userStoppedActiveRun = false

        if (!updatedIsResumed || updatedIsBusy || hasFailure) {
            // 后台完成、主动停止或报错中断：静默推进游标，切回前台也不补播
            lastAutoReadMsgId = curLatest?.id
            return@LaunchedEffect
        }
        if (TtsPreferencesHelper.shouldAutoRead(
                autoReadEnabled = updatedAutoReadEnabled,
                isScreenResumed = updatedIsResumed,
                isRunning = updatedIsBusy,
                sessionId = sid,
                latestAssistant = curLatest,
                lastAutoReadMsgId = lastAutoReadMsgId,
                hasRunFailure = hasFailure,
            )
        ) {
            val target = curLatest ?: return@LaunchedEffect
            lastAutoReadMsgId = target.id
            ttsSpeaker.speak(target.id, target.content)
        } else {
            lastAutoReadMsgId = curLatest?.id
        }
    }
    val isCurrentSessionStreamingAssistant = isCurrentSessionRunning &&
        messages.lastOrNull()?.role == "assistant"
    val completedCount = if (isCurrentSessionStreamingAssistant) {
        (messages.size - 1).coerceAtLeast(0)
    } else {
        messages.size
    }
    val lastCompletedMsg = if (completedCount > 0) messages[completedCount - 1] else null
    val lastCompletedMsgId = lastCompletedMsg?.id
    val lastCompletedVersion = lastCompletedMsg?.activeVersionIndex ?: 0
    val lastCompletedContentLen = lastCompletedMsg?.content?.length ?: 0
    val nonStreamingEditSig = if (isCurrentSessionStreamingAssistant) {
        0
    } else {
        messages.fold(0) { acc, m -> acc * 31 + m.activeVersionIndex * 17 + m.content.length }
    }
    val completedArtifactMessages = remember(
        session?.id,
        completedCount,
        lastCompletedMsgId,
        lastCompletedVersion,
        lastCompletedContentLen,
        nonStreamingEditSig,
    ) {
        if (completedCount == messages.size) messages else messages.subList(0, completedCount).toList()
    }
    val completedArtifactKey = remember(
        session?.id,
        completedCount,
        lastCompletedMsgId,
        lastCompletedVersion,
        lastCompletedContentLen,
        nonStreamingEditSig,
    ) {
        completedArtifactMessages.fold(0) { acc, m ->
            acc * 31 + m.id.hashCode() + m.activeVersionIndex * 17 + m.content.length
        }
    }
    val sessionArtifacts by produceState<List<ChatArtifact>>(
        initialValue = emptyList(),
        session?.id,
        completedCount,
        completedArtifactKey,
    ) {
        val snapshot = completedArtifactMessages
        value = if (snapshot.isEmpty()) {
            emptyList()
        } else {
            withContext(Dispatchers.Default) {
                ArtifactExtractor.extractFromMessages(snapshot)
            }
        }
    }
    val artifactsByMsgId = remember(sessionArtifacts) {
        sessionArtifacts.groupBy { it.messageId }
    }
    val bookmarkedMsgIds = remember(bookmarks, session?.id) {
        val sid = session?.id ?: return@remember emptySet<String>()
        bookmarks.asSequence().filter { it.sessionId == sid }.map { it.messageId }.toSet()
    }
    LaunchedEffect(session?.id) {
        if (showArtifactStudio) {
            showArtifactStudio = false
        }
        if (adHocArtifactList != null) {
            adHocArtifactList = null
        }
        if (fullscreenCodeTarget != null) {
            fullscreenCodeTarget = null
        }
        if (fullscreenTableTarget != null) {
            fullscreenTableTarget = null
        }
        if (replyDiffTarget != null) {
            replyDiffTarget = null
        }
    }
    LaunchedEffect(sessionArtifacts.isEmpty(), adHocArtifactList) {
        if (showArtifactStudio && adHocArtifactList == null && sessionArtifacts.isEmpty()) {
            showArtifactStudio = false
        }
    }

    // 页内搜索匹配索引（基于归并后的 renderItems，同时覆盖正文与折叠时间线内的思考/工具步骤）
    val searchMatches = remember(renderItems, inChatQuery, showInChatSearch) {
        val q = inChatQuery.trim()
        if (!showInChatSearch || q.isEmpty()) emptyList()
        else renderItems.mapIndexedNotNull { idx, item ->
            val hit = when (item) {
                is ChatRenderItem.UserTurn -> item.message.content.contains(q, ignoreCase = true)
                is ChatRenderItem.AssistantTurn -> {
                    item.anchorMessage.content.contains(q, ignoreCase = true) ||
                        item.anchorMessage.thinking?.contains(q, ignoreCase = true) == true ||
                        item.processSteps.any { step ->
                            when (step) {
                                is ProcessStep.Thought -> step.text.contains(q, ignoreCase = true)
                                is ProcessStep.TransitionNote -> step.text.contains(q, ignoreCase = true)
                                is ProcessStep.ToolStep -> step.targetSummary.contains(q, ignoreCase = true) ||
                                    step.call.name.contains(q, ignoreCase = true) ||
                                    step.resultMsg?.toolResult?.contains(q, ignoreCase = true) == true
                            }
                        }
                }
            }
            if (hit) idx else null
        }
    }
    LaunchedEffect(searchMatches) {
        activeMatchIdx = 0
        val first = searchMatches.firstOrNull()
        if (first != null) {
            runCatching { listState.animateScrollToItem(first) }
        }
    }
    val focusedSearchMsgIdx = if (showInChatSearch && searchMatches.isNotEmpty()) {
        searchMatches.getOrNull(activeMatchIdx.coerceIn(0, searchMatches.lastIndex))
    } else null
    LaunchedEffect(focusedSearchMsgIdx, inChatQuery, renderItems) {
        val fIdx = focusedSearchMsgIdx ?: return@LaunchedEffect
        val q = inChatQuery.trim()
        if (q.isEmpty()) return@LaunchedEffect
        val item = renderItems.getOrNull(fIdx) as? ChatRenderItem.AssistantTurn ?: return@LaunchedEffect
        if (!item.anchorMessage.content.contains(q, ignoreCase = true) && item.processSteps.isNotEmpty()) {
            forceExpandedTimelineLeadId = item.leadMessageId
        }
    }

    // ============ 统一智能滚动控制器（底部锚点判定 + 子组件隔离 IME 动画） ============
    val nearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            if (info.totalItemsCount <= 1 || info.visibleItemsInfo.isEmpty()) return@derivedStateOf true
            info.visibleItemsInfo.any { it.key == "bottom-anchor" }
        }
    }
    val scrollFabThresholdPx = with(LocalDensity.current) { 48.dp.roundToPx() }
    val showScrollToBottomFab by remember(scrollFabThresholdPx) {
        derivedStateOf {
            if (nearBottom || !listState.canScrollForward) return@derivedStateOf false
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            if (info.totalItemsCount <= 1 || visible.isEmpty()) return@derivedStateOf false
            val lastContentIdx = (info.totalItemsCount - 2).coerceAtLeast(0)
            val lastVisible = visible.last()
            if (lastVisible.index < lastContentIdx) {
                true
            } else {
                val itemBottom = lastVisible.offset + lastVisible.size
                val contentViewportEnd = info.viewportEndOffset - info.afterContentPadding
                (itemBottom - contentViewportEnd) > scrollFabThresholdPx
            }
        }
    }
    var autoFollow by remember(sessionKey) { mutableStateOf(true) }

    // W24：离主线程加载当前会话文件快照，驱动本轮文件改动摘要条与批量回滚
    var checkpointDigestTick by remember(sessionKey) { mutableIntStateOf(0) }
    val completedToolStepsCount = remember(renderItems) {
        renderItems.sumOf { (it as? ChatRenderItem.AssistantTurn)?.completedToolCount ?: 0 }
    }
    val sessionCheckpoints by produceState<List<FileCheckpoint>>(
        initialValue = emptyList(),
        session?.id,
        renderItems.size,
        completedToolStepsCount,
        checkpointDigestTick,
    ) {
        val activeSid = session?.id.orEmpty()
        value = withContext(Dispatchers.IO) {
            runCatching {
                val all = vm.checkpointRepo.list()
                if (activeSid.isBlank()) all else all.filter { it.sessionId == activeSid || it.sessionId.isBlank() }
            }.getOrDefault(emptyList())
        }
    }
    var dismissedFollowUpLeadId by remember(sessionKey) { mutableStateOf<String?>(null) }

    fun openCheckpointDiffForPath(relPath: String, preferredCheckpointId: String? = null) {
        Haptics.tick(view)
        scope.launch {
            val norm = relPath.trim().replace('\\', '/').trimStart('/')
            val activeSid = session?.id.orEmpty()
            val prefId = preferredCheckpointId?.takeIf { it.isNotBlank() }
            val found = withContext(Dispatchers.IO) {
                val allCps = vm.checkpointRepo.list()
                val matched =
                    prefId?.let { id -> allCps.firstOrNull { it.id == id } }
                        ?: allCps.firstOrNull { cp ->
                            cp.sessionId == activeSid && cp.relPath.equals(norm, ignoreCase = true)
                        } ?: allCps.firstOrNull { cp ->
                            cp.relPath.equals(norm, ignoreCase = true)
                        } ?: allCps.firstOrNull { cp ->
                            cp.sessionId == activeSid && cp.relPath.endsWith("/$norm", ignoreCase = true)
                        } ?: allCps.firstOrNull { cp ->
                            cp.relPath.endsWith("/$norm", ignoreCase = true)
                        }
                matched?.let { cp ->
                    val before = vm.checkpointRepo.readBeforeContent(cp.id).orEmpty()
                    val curFile = vm.workspaceRepo.resolve(cp.relPath)
                    val after = if (curFile.isFile && curFile.length() <= 2_000_000L) {
                        runCatching { curFile.readText() }.getOrDefault("")
                    } else {
                        ""
                    }
                    Triple(cp, before, after)
                }
            }
            if (found != null) {
                inspectingCheckpoint = found
            } else {
                vm.refreshCheckpoints()
                showCheckpointSheet = true
                vm.toast.value = "未找到该文件快照，已打开回滚历史"
            }
        }
    }

    LaunchedEffect(sessionKey) {
        if (vm.pendingScrollTarget.value != null) return@LaunchedEffect
        val saved = vm.chatScrollMap[sessionKey] ?: -1
        if (saved in renderItems.indices) {
            runCatching { listState.scrollToItem(saved) }
            autoFollow = saved >= (renderItems.lastIndex - 1).coerceAtLeast(0)
        } else if (bottomAnchorIndex > 0) {
            runCatching { listState.scrollToItem(bottomAnchorIndex) }
            autoFollow = true
        }
    }

    // W6-2 / W7 / W18 全局搜索与收藏夹跨会话瞬跳定位 + 折叠时间线自动展开（进入目标会话后无论命中与否一律清空）
    LaunchedEffect(pendingScrollTarget, session?.id, renderItems.size) {
        val (targetSid, targetId) = pendingScrollTarget ?: return@LaunchedEffect
        if (session?.id != targetSid) return@LaunchedEffect
        val targetIdx = renderItems.indexOfFirst { it.containsMessageId(targetId) }
        vm.pendingScrollTarget.value = null
        if (targetIdx >= 0) {
            autoFollow = false
            highlightedJumpMsgId = targetId
            val targetItem = renderItems.getOrNull(targetIdx)
            if (targetItem is ChatRenderItem.AssistantTurn && targetItem.anchorMessage.id != targetId) {
                forceExpandedTimelineLeadId = targetItem.leadMessageId
            }
            delay(60L)
            runCatching { listState.animateScrollToItem(targetIdx) }
        }
    }
    LaunchedEffect(highlightedJumpMsgId) {
        if (highlightedJumpMsgId != null) {
            delay(2600L)
            highlightedJumpMsgId = null
        }
    }

    LaunchedEffect(listState, sessionKey) {
        snapshotFlow { Triple(listState.firstVisibleItemIndex, listState.isScrollInProgress, nearBottom) }
            .collect { (firstIdx, dragging, atBottom) ->
                vm.chatScrollMap[sessionKey] = firstIdx
                if (dragging && !atBottom) {
                    autoFollow = false
                } else if (atBottom) {
                    autoFollow = true
                }
            }
    }

    val tailTextLen = messages.lastOrNull()?.content?.length ?: 0
    val tailThinkingLen = messages.lastOrNull()?.thinking?.length ?: 0
    val tailToolsCount = messages.lastOrNull()?.toolCalls?.size ?: 0
    val arenaStreamLen = activeArena?.slots?.sumOf { it.content.length + it.thinking.length } ?: 0
    LaunchedEffect(
        renderItems.size,
        messages.size,
        tailTextLen,
        tailThinkingLen,
        tailToolsCount,
        activeArena != null,
        arenaStreamLen,
        pendingApproval?.first?.toolCall?.id,
    ) {
        if (bottomAnchorIndex > 0 && autoFollow && !listState.isScrollInProgress) {
            runCatching { listState.scrollToItem(bottomAnchorIndex) }
        }
    }

    ImeScrollFollower(
        listState = listState,
        targetIndex = bottomAnchorIndex,
        autoFollow = autoFollow,
    )

    val activeProvider = settings.providers.find { it.id == session?.providerId && it.enabled }
        ?: settings.providers.firstOrNull { it.isDefault && it.enabled }
        ?: settings.providers.firstOrNull { it.enabled }
        ?: settings.providers.firstOrNull()
    val curModelId = session?.modelId
        ?: activeProvider?.enabledModels?.firstOrNull { ModelRegistry.isChatModel(it) }
        ?: activeProvider?.enabledModels?.firstOrNull()
        ?: ""
    val modelLabel = curModelId.ifBlank { null }
    val modelMaxCtx = ModelRegistry.lookup(curModelId).contextLength ?: Int.MAX_VALUE

    // W6-1 可用于双模型同屏对比的启用模型清单
    val availableArenaSlots = remember(settings.providers) {
        settings.providers
            .filter { it.enabled && it.enabledModels.isNotEmpty() }
            .flatMap { p -> p.enabledModels.map { m -> ArenaSlotConfig(provider = p, modelId = m) } }
    }

    // W6-5 提示词变量与起步配方统一路由（含 {{变量}} 时弹出交互填写框，否则静默展开内置宏）
    fun buildPromptMacros(): Map<String, String> = PromptVariableEngine.buildDefaultMacros(
        modelName = curModelId,
        workspacePath = wsRoot.absolutePath,
    )

    fun handleRenderedPrompt(rendered: String, launchArena: Boolean, autoSend: Boolean) {
        if (rendered.isBlank()) return
        if (launchArena) {
            if (isBusy) {
                input = if (input.isBlank()) rendered else "$input\n$rendered"
                vm.toast.value = "当前正在生成中，已将对比提示词保留到输入框"
            } else if (availableArenaSlots.size >= 2) {
                arenaPrefillPrompt = rendered
                showArenaPicker = true
            } else {
                input = if (input.isBlank()) rendered else "$input\n$rendered"
                vm.toast.value = "双模型对比需要至少启用 2 个模型，已填入输入框"
            }
        } else if (autoSend) {
            val sent = submitCurrentDraft(
                overrideText = rendered,
                overrideAttachments = emptyList(),
                clearComposer = false,
            )
            if (sent) autoFollow = true
        } else {
            input = if (input.isBlank()) rendered else "$input\n$rendered"
        }
    }

    fun triggerTemplateOrRecipe(title: String, template: String, launchArena: Boolean) {
        if (PromptVariableEngine.hasInteractiveVariables(template)) {
            pendingPromptFill = Triple(title, template, launchArena)
        } else {
            val rendered = PromptVariableEngine.render(
                template = template,
                values = emptyMap(),
                macros = buildPromptMacros(),
            )
            handleRenderedPrompt(rendered, launchArena = launchArena, autoSend = false)
        }
    }

    // 抽屉与全局搜索会话合并（仅在抽屉或全局搜索打开时构建，隔离流式逐 token 重组）
    val drawerVisible = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open
    val activeDrawerMeta = session?.let { s ->
        listOf(s.id, s.title, s.updatedAt, s.pinned, s.folder, s.tags, s.messages.size)
    }
    val mergedDrawerSessions = remember(drawerVisible || showUniversalSearch, sessions, activeDrawerMeta) {
        if (!drawerVisible && !showUniversalSearch) return@remember emptyList<ChatSession>()
        val active = session
        if (active == null) sessions
        else if (sessions.any { it.id == active.id }) sessions.map { if (it.id == active.id) active else it }
        else listOf(active) + sessions
    }

    fun shareBatchSessionsZip(selectedSessions: List<ChatSession>) {
        if (selectedSessions.isEmpty() || batchExportBusy) return
        batchExportBusy = true
        scope.launch {
            try {
                val zipRes = withContext(Dispatchers.IO) {
                    val shareDir = File(context.cacheDir, "preview_share").apply { mkdirs() }
                    val destZip = File(shareDir, "sessions_${System.currentTimeMillis()}.zip")
                    vm.batchExportSessionsZip(selectedSessions, destZip)
                }
                zipRes.onSuccess { zipFile ->
                    runCatching {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zipFile)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/zip"
                            putExtra(Intent.EXTRA_SUBJECT, "${AppConfig.APP_NAME} 批量会话导出 (${selectedSessions.size})")
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "分享批量导出 ZIP"))
                    }.onFailure { err ->
                        vm.toast.value = "无法打开系统分享：${err.message}"
                    }
                }.onFailure { err ->
                    vm.toast.value = "批量导出 ZIP 失败：${err.message ?: "未知错误"}"
                }
            } finally {
                batchExportBusy = false
            }
        }
    }

    fun shareSessionExport(targetSession: ChatSession, asJson: Boolean) {
        scope.launch {
            val content = withContext(Dispatchers.IO) {
                if (asJson) vm.exportSessionJson(targetSession.id)
                else vm.exportSessionMarkdown(targetSession.id)
            }
            if (content.isBlank()) {
                vm.toast.value = "该会话暂无可导出的内容"
                return@launch
            }
            val shareIntent = withContext(Dispatchers.IO) {
                runCatching {
                    val shareDir = File(context.cacheDir, "preview_share").apply { mkdirs() }
                    val safeTitle = targetSession.title.ifBlank { "session" }
                        .replace(Regex("[^\\w\\u4e00-\\u9fa5.-]"), "_")
                        .take(32)
                    val ext = if (asJson) "json" else "md"
                    val outFile = File(shareDir, "${safeTitle}_${targetSession.id.take(6)}.$ext")
                    outFile.writeText(content)
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                    Intent(Intent.ACTION_SEND).apply {
                        type = if (asJson) "application/json" else "text/markdown"
                        putExtra(Intent.EXTRA_SUBJECT, targetSession.title.ifBlank { AppConfig.APP_NAME })
                        putExtra(Intent.EXTRA_STREAM, uri)
                        if (content.length <= 40_000) {
                            putExtra(Intent.EXTRA_TEXT, content)
                        }
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }.getOrElse {
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, targetSession.title.ifBlank { AppConfig.APP_NAME })
                        putExtra(Intent.EXTRA_TEXT, content.take(80_000))
                    }
                }
            }
            runCatching {
                context.startActivity(Intent.createChooser(shareIntent, if (asJson) "导出会话 JSON" else "导出会话 Markdown"))
            }.onFailure {
                vm.toast.value = "无法打开系统分享：${it.message}"
            }
        }
    }

    val latestSessionArtifacts by rememberUpdatedState(sessionArtifacts)
    fun openArtifactStudioForBlock(code: String, rawLang: String) {
        val normLang = rawLang.trim().lowercase(Locale.ROOT)
        val diagramKind = DiagramPreviewRenderer.normalizeDiagramKind(rawLang, code)
        val targetKind = when {
            diagramKind == "svg" || normLang == "svg" -> ArtifactKind.SVG
            diagramKind == "mermaid" || normLang == "mermaid" -> ArtifactKind.MERMAID
            normLang == "html" || normLang == "htm" -> ArtifactKind.HTML
            else -> ArtifactKind.CODE
        }
        val trimmed = code.trim()
        val matched = latestSessionArtifacts.lastOrNull { art ->
            art.kind == targetKind && art.content.trim() == trimmed
        } ?: latestSessionArtifacts.lastOrNull { art ->
            art.content.trim() == trimmed
        }
        if (matched != null) {
            adHocArtifactList = null
            selectedArtifactId = matched.id
            showArtifactStudio = true
        } else {
            val syntheticId = "adhoc_${targetKind.name.lowercase(Locale.ROOT)}_${trimmed.hashCode()}"
            val fallbackTitle = when (targetKind) {
                ArtifactKind.HTML -> "HTML 预览"
                ArtifactKind.SVG -> "SVG 图形"
                ArtifactKind.MERMAID -> "Mermaid 图表"
                else -> rawLang.ifBlank { "代码片段" }
            }
            val synthetic = ChatArtifact(
                id = syntheticId,
                groupKey = syntheticId,
                title = fallbackTitle,
                kind = targetKind,
                language = normLang.ifBlank { targetKind.defaultExt },
                content = trimmed,
                messageId = "",
                versionNumber = 1,
                totalVersions = 1,
                timestamp = System.currentTimeMillis(),
            )
            adHocArtifactList = listOf(synthetic)
            selectedArtifactId = syntheticId
            showArtifactStudio = true
        }
    }

    // 记住代码块工具条回调（W15：全屏阅读器 + HTML/SVG/Mermaid 直达成品工作台 + 沙箱运行 + 存文件 + 复制）
    val codeBlockHeader = remember(clipboard, wsRoot) {
        @Composable { block: CodeBlockContent ->
            val rawLang = block.label.ifBlank { block.language }.trim()
            val normLang = rawLang.lowercase(Locale.ROOT)
            val diagramKind = DiagramPreviewRenderer.normalizeDiagramKind(rawLang, block.code)
            val isHtml = normLang == "html" || normLang == "htm"
            val isArtifactPreviewable = isHtml || diagramKind == "svg" || diagramKind == "mermaid"
            val isRunnable = DiagramPreviewRenderer.isRunnableLanguage(rawLang)

            @Composable
            fun HeaderChipAction(label: String, onClick: () -> Unit) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onClick)
                        .padding(horizontal = 6.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
            ) {
                Text(
                    rawLang.ifBlank { "code" },
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = Mono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        Haptics.tick(view)
                        fullscreenCodeTarget = block.code to rawLang
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.OpenInFull,
                        contentDescription = "全屏阅读代码",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                }
                if (isArtifactPreviewable) {
                    HeaderChipAction("预览") {
                        Haptics.tick(view)
                        openArtifactStudioForBlock(block.code, rawLang)
                    }
                } else if (diagramKind != null) {
                    HeaderChipAction("预览") {
                        Haptics.tick(view)
                        previewDiagram = diagramKind to block.code
                    }
                }
                if (isRunnable) {
                    HeaderChipAction("运行") {
                        Haptics.tick(view)
                        runCodeTarget = rawLang to block.code
                    }
                }
                HeaderChipAction("存文件") {
                    val ext = codeExtOf(normLang)
                    val fileName = "snippet_${System.currentTimeMillis() % 100000}.$ext"
                    Haptics.confirm(view)
                    vm.saveCodeSnippetToWorkspace(fileName, block.code)
                }
                HeaderChipAction("复制") {
                    clipboard.setText(AnnotatedString(block.code))
                    Haptics.tick(view)
                    vm.toast.value = "已复制代码 · ${block.code.length} 字"
                }
            }
        }
    }

    val scheme = MaterialTheme.colorScheme
    val isDarkSurface = scheme.background.luminance() < 0.5f
    val mdRendererTheme = remember(
        scheme.primary,
        scheme.surfaceContainerLow,
        scheme.outlineVariant,
    ) {
        MarkdownRendererTheme(
            primary = scheme.primary,
            surface = scheme.surfaceContainerLow,
            outlineVariant = scheme.outlineVariant,
        )
    }

    val drawerBg = if (scheme.background == Color.Black) Color(0xFF0A0A09) else scheme.surfaceContainerLow

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = drawerBg,
                modifier = Modifier.fillMaxHeight().widthIn(max = 316.dp),
            ) {
                if (drawerVisible) {
                    Column(Modifier.fillMaxSize()) {
                    SessionDrawerContent(
                        sessions = mergedDrawerSessions,
                        activeSessionId = session?.id,
                        draftSessionIds = draftSessionIds,
                        folderOf = { it.folder },
                        tagsOf = { it.tags },
                        query = drawerQuery,
                        onQueryChange = { drawerQuery = it },
                        activeFolder = drawerFolder,
                        onActiveFolderChange = { drawerFolder = it },
                        activeTag = drawerTag,
                        onActiveTagChange = { drawerTag = it },
                        pinnedOnly = drawerPinnedOnly,
                        onPinnedOnlyChange = { drawerPinnedOnly = it },
                        batchExportBusy = batchExportBusy,
                        onNewSession = {
                            vm.openSession(null)
                            scope.launch { drawerState.close() }
                        },
                        onSelectSession = { s ->
                            vm.openSession(s.id)
                            scope.launch { drawerState.close() }
                        },
                        onOpenUniversalSearch = {
                            scope.launch { drawerState.close() }
                            showUniversalSearch = true
                        },
                        onOpenCharacters = { showCharacters = true },
                        onTogglePin = { s -> vm.togglePinSession(s.id) },
                        onRenameSession = { s -> renamingSession = s },
                        onUpdateFolderAndTags = { s, folder, tags ->
                            vm.setSessionFolderAndTags(s.id, folder, tags)
                            Haptics.confirm(view)
                            vm.toast.value = "已更新分组与标签"
                        },
                        onExportMarkdown = { s -> shareSessionExport(s, asJson = false) },
                        onExportJson = { s -> shareSessionExport(s, asJson = true) },
                        onDeleteSession = { s -> deletingSession = s },
                        onBatchMoveFolder = { ids, targetFolder ->
                            vm.batchMoveSessions(ids, targetFolder)
                            Haptics.confirm(view)
                            vm.toast.value = if (targetFolder.isBlank()) {
                                "已移出分组（${ids.size} 个会话）"
                            } else {
                                "已移至「$targetFolder」（${ids.size} 个会话）"
                            }
                        },
                        onBatchExportZip = { selected ->
                            shareBatchSessionsZip(selected)
                        },
                        onBatchDelete = { ids ->
                            Haptics.reject(view)
                            val removed = vm.batchDeleteSessions(ids)
                            if (removed.isNotEmpty()) {
                                deletedSessionsForUndo = removed
                            }
                        },
                        onBatchModeChanged = { drawerBatchMode = it },
                        projects = settings.projects,
                        onOpenProjectHub = { proj ->
                            scope.launch {
                                drawerState.close()
                                projectHubTarget = proj
                                projectHubStartInCreate = false
                                showProjectHub = true
                            }
                        },
                        onCreateProject = {
                            scope.launch {
                                drawerState.close()
                                projectHubTarget = null
                                projectHubStartInCreate = true
                                showProjectHub = true
                            }
                        },
                        onAiRenameSession = { sid -> vm.aiRenameSession(sid) },
                        modifier = Modifier.weight(1f),
                    )
                    if (!drawerBatchMode) {
                        HorizontalDivider()
                        @Composable
                        fun DrawerQuickChip(
                            icon: ImageVector,
                            label: String,
                            count: Int,
                            tint: Color,
                            onClick: () -> Unit,
                            modifier: Modifier = Modifier,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(onClick = onClick),
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = label,
                                            tint = tint,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Text(
                                            text = count.toString(),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = Mono,
                                            fontWeight = FontWeight.SemiBold,
                                            color = tint,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            DrawerQuickChip(
                                icon = Icons.Filled.AutoAwesome,
                                label = "预设",
                                count = assistantPresets.size,
                                tint = MaterialTheme.colorScheme.primary,
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    showAssistantPresets = true
                                },
                                modifier = Modifier.weight(1f),
                            )
                            DrawerQuickChip(
                                icon = Icons.Filled.Bolt,
                                label = "工作流",
                                count = workflowMacros.size,
                                tint = MaterialTheme.colorScheme.tertiary,
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    showWorkflowSheet = true
                                },
                                modifier = Modifier.weight(1f),
                            )
                            DrawerQuickChip(
                                icon = Icons.Filled.Star,
                                label = "收藏夹",
                                count = bookmarks.size,
                                tint = MaterialTheme.colorScheme.primary,
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    showBookmarksSheet = true
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    }
                }
            }
        },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    tonalElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (selectionMode) {
                        val allSelectableIds = remember(renderItems) {
                            renderItems.flatMap { item ->
                                when (item) {
                                    is ChatRenderItem.UserTurn -> listOf(item.message.id)
                                    is ChatRenderItem.AssistantTurn -> item.allMessageIds
                                }
                            }.toSet()
                        }
                        val allSelected = allSelectableIds.isNotEmpty() && selectedMsgIds.containsAll(allSelectableIds)
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .heightIn(min = 52.dp)
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                IconButton(
                                    onClick = {
                                        Haptics.tick(view)
                                        exitSelectionMode()
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "退出多选",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                                Text(
                                    text = "已选 $selectedTurnCount 条",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontFamily = LocalEditorialFontFamily.current,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Normal,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                                )
                                TextButton(
                                    onClick = {
                                        Haptics.tick(view)
                                        selectedMsgIds = if (allSelected) emptySet() else allSelectableIds
                                    },
                                ) {
                                    Text(
                                        text = if (allSelected) "取消全选" else "全选",
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        Haptics.tick(view)
                                        exitSelectionMode()
                                    },
                                ) {
                                    Text(
                                        text = "取消",
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            )
                        }
                    } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        IconButton(
                            onClick = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                scope.launch { drawerState.open() }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Menu,
                                contentDescription = "会话列表",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }

                        // 中央静谧居中标题槽：空首页留白零重复（所属项目时仅显轻量项目胶囊）；活跃会话居中展示标题，点击重命名会话
                        val activeProject = remember(session?.folder, settings.projects) {
                            vm.resolveProjectForSession(session)
                        }
                        val topBarScrollInteraction = remember { MutableInteractionSource() }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                                .combinedClickable(
                                    enabled = renderItems.isNotEmpty(),
                                    interactionSource = topBarScrollInteraction,
                                    indication = null,
                                    onClick = {},
                                    onDoubleClick = {
                                        Haptics.tick(view)
                                        autoFollow = false
                                        scope.launch { runCatching { listState.animateScrollToItem(0) } }
                                    },
                                )
                                .padding(horizontal = 4.dp),
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                if (renderItems.isNotEmpty()) {
                                    val topBarTitleText = session?.title
                                        ?.takeIf { it.isNotBlank() }
                                        ?: "当前会话"
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(enabled = session != null) {
                                                session?.let { cur ->
                                                    Haptics.tick(view)
                                                    keyboardController?.hide()
                                                    focusManager.clearFocus()
                                                    renamingSession = cur
                                                }
                                            }
                                            .padding(horizontal = 8.dp, vertical = if (activeProject != null) 2.dp else 6.dp),
                                    ) {
                                        Text(
                                            text = topBarTitleText,
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontSize = if (activeProject != null) 14.sp else 15.sp,
                                                lineHeight = if (activeProject != null) 18.sp else 20.sp,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isBusy) {
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = "●",
                                                color = MaterialTheme.colorScheme.primary,
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        }
                                    }
                                }
                                if (activeProject != null) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                                        tonalElevation = 0.dp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable {
                                                Haptics.tick(view)
                                                keyboardController?.hide()
                                                focusManager.clearFocus()
                                                projectHubTarget = activeProject
                                                projectHubStartInCreate = false
                                                showProjectHub = true
                                            },
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Folder,
                                                contentDescription = "项目空间",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(11.dp),
                                            )
                                            Text(
                                                text = activeProject.name,
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(max = 140.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (sessionArtifacts.isNotEmpty()) {
                            val effectiveWidthDp = LocalConfiguration.current.screenWidthDp /
                                settings.theme.uiScale.coerceAtLeast(0.85f)
                            val compactArtifactPill = effectiveWidthDp < 400f
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                tonalElevation = 0.dp,
                                modifier = Modifier
                                    .padding(end = 2.dp)
                                    .clip(RoundedCornerShape(50))
                                    .clickable {
                                        Haptics.tick(view)
                                        adHocArtifactList = null
                                        selectedArtifactId = sessionArtifacts.lastOrNull()?.id
                                        showArtifactStudio = true
                                    },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    modifier = Modifier.padding(
                                        horizontal = if (compactArtifactPill) 8.dp else 9.dp,
                                        vertical = 4.dp,
                                    ),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AutoAwesome,
                                        contentDescription = "成品工作台 (${sessionArtifacts.size})",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = if (compactArtifactPill) {
                                            sessionArtifacts.size.toString()
                                        } else {
                                            "成品 (${sessionArtifacts.size})"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = {
                                Haptics.tick(view)
                                focusManager.clearFocus()
                                vm.openSession(null)
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = "新建会话",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }

                        var showMore by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { showMore = true }) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = "更多",
                                    tint = if (showInChatSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (showInChatSearch) "关闭页内搜索" else "页内搜索") },
                                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                                    onClick = {
                                        showMore = false
                                        showInChatSearch = !showInChatSearch
                                        if (!showInChatSearch) {
                                            inChatQuery = ""
                                            forceExpandedTimelineLeadId = null
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("全局搜索") },
                                    leadingIcon = { Icon(Icons.Filled.ManageSearch, null) },
                                    onClick = { showMore = false; showUniversalSearch = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("智能体预设") },
                                    leadingIcon = { Icon(Icons.Filled.AutoAwesome, null) },
                                    onClick = { showMore = false; showAssistantPresets = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("工作流宏") },
                                    leadingIcon = { Icon(Icons.Filled.Bolt, null) },
                                    onClick = { showMore = false; showWorkflowSheet = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("收藏夹 (${bookmarks.size})") },
                                    leadingIcon = { Icon(Icons.Filled.Star, null) },
                                    onClick = { showMore = false; showBookmarksSheet = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("双模型对比") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.CompareArrows, null) },
                                    onClick = {
                                        showMore = false
                                        when {
                                            isBusy -> vm.toast.value = "当前正在生成中，请先停止"
                                            availableArenaSlots.size < 2 -> vm.toast.value = "双模型对比需要至少启用 2 个模型"
                                            else -> {
                                                arenaPrefillPrompt = input.trim()
                                                showArenaPicker = true
                                            }
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("对话大纲") },
                                    leadingIcon = { Icon(Icons.Filled.Toc, null) },
                                    onClick = { showMore = false; showOutline = true },
                                )
                                if (sessionArtifacts.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("成品工作台 (${sessionArtifacts.size})") },
                                        leadingIcon = { Icon(Icons.Filled.AutoAwesome, null) },
                                        onClick = {
                                            showMore = false
                                            adHocArtifactList = null
                                            selectedArtifactId = sessionArtifacts.lastOrNull()?.id
                                            showArtifactStudio = true
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("工作区知识库") },
                                    leadingIcon = { Icon(Icons.Filled.Description, null) },
                                    onClick = { showMore = false; showKnowledgeBase = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("上下文占用") },
                                    leadingIcon = { Icon(Icons.Filled.Memory, null) },
                                    onClick = { showMore = false; showContextInspector = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("工作区") },
                                    leadingIcon = { Icon(Icons.Filled.Folder, null) },
                                    onClick = { showMore = false; vm.navRequest.value = "workspace" },
                                )
                                DropdownMenuItem(
                                    text = { Text("终端") },
                                    leadingIcon = { Icon(Icons.Filled.Dvr, null) },
                                    onClick = { showMore = false; vm.navRequest.value = "terminal" },
                                )
                                DropdownMenuItem(
                                    text = { Text("设置") },
                                    leadingIcon = { Icon(Icons.Filled.Settings, null) },
                                    onClick = { showMore = false; vm.navRequest.value = "settings" },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("会话设置") },
                                    leadingIcon = { Icon(Icons.Filled.Tune, null) },
                                    onClick = { showMore = false; showSessionSettings = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("文件回滚历史") },
                                    leadingIcon = { Icon(Icons.Filled.Restore, null) },
                                    onClick = {
                                        showMore = false
                                        vm.refreshCheckpoints()
                                        showCheckpointSheet = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (session?.contextBoundaryMsgId != null) "恢复完整上下文"
                                            else "开启新上下文（保留历史）",
                                        )
                                    },
                                    leadingIcon = { Icon(Icons.Filled.History, null) },
                                    onClick = {
                                        showMore = false
                                        if (session?.contextBoundaryMsgId != null) {
                                            vm.clearContextBoundary()
                                        } else {
                                            vm.insertContextBoundary()
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("从本会话提取记忆") },
                                    leadingIcon = { Icon(Icons.Filled.Psychology, null) },
                                    onClick = {
                                        showMore = false
                                        val recent = messages
                                            .filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }
                                            .takeLast(24)
                                        launchMemoryExtraction(recent)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("导出与打印") },
                                    leadingIcon = { Icon(Icons.Filled.Share, null) },
                                    onClick = {
                                        showMore = false
                                        if (session != null) {
                                            exportSingleMsg = null
                                            showExportSheet = true
                                        } else {
                                            vm.toast.value = "当前没有可导出的会话"
                                        }
                                    },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("API 提供商") },
                                    leadingIcon = { Icon(Icons.Filled.AutoAwesome, null) },
                                    onClick = { showMore = false; vm.navRequest.value = "providers" },
                                )
                                DropdownMenuItem(
                                    text = { Text("压缩会话") },
                                    leadingIcon = { Icon(Icons.Filled.Schedule, null) },
                                    onClick = { showMore = false; vm.compactSessionNow() },
                                )
                            }
                        }
                    }
                    }
                }
            },
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .background(MaterialTheme.colorScheme.background),
            ) {
                // 页内搜索条（Claude 极简胶囊 + 自动聚焦 + 匹配计数 + 上一条/下一条跳转）
                if (showInChatSearch) {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        tonalElevation = 0.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                ClaudeSearchPill(
                                    value = inChatQuery,
                                    onValueChange = { inChatQuery = it },
                                    placeholder = "搜索当前对话…",
                                    modifier = Modifier.weight(1f).focusRequester(searchFocusRequester),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (searchMatches.isEmpty()) "0/0" else "${activeMatchIdx + 1}/${searchMatches.size}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = Mono,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                IconButton(
                                    enabled = searchMatches.isNotEmpty(),
                                    onClick = {
                                        if (searchMatches.isNotEmpty()) {
                                            activeMatchIdx = (activeMatchIdx - 1 + searchMatches.size) % searchMatches.size
                                            scope.launch { runCatching { listState.animateScrollToItem(searchMatches[activeMatchIdx]) } }
                                        }
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(Icons.Filled.KeyboardArrowUp, "上一处匹配", Modifier.size(20.dp))
                                }
                                IconButton(
                                    enabled = searchMatches.isNotEmpty(),
                                    onClick = {
                                        if (searchMatches.isNotEmpty()) {
                                            activeMatchIdx = (activeMatchIdx + 1) % searchMatches.size
                                            scope.launch { runCatching { listState.animateScrollToItem(searchMatches[activeMatchIdx]) } }
                                        }
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(Icons.Filled.KeyboardArrowDown, "下一处匹配", Modifier.size(20.dp))
                                }
                                IconButton(
                                    onClick = {
                                        showInChatSearch = false
                                        inChatQuery = ""
                                        forceExpandedTimelineLeadId = null
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(Icons.Filled.Close, "关闭搜索", Modifier.size(18.dp))
                                }
                            }
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            )
                        }
                    }
                }

                // 消息列表区 + 底部居中「回到底部」悬浮按钮
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (renderItems.isEmpty() && activeArena == null) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val compactHeight = maxHeight < 260.dp
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                EmptyHint(
                                    onQuickPrompt = { title, template, launchArena ->
                                        Haptics.tick(view)
                                        triggerTemplateOrRecipe(
                                            title = title,
                                            template = template,
                                            launchArena = launchArena,
                                        )
                                    },
                                    onOpenAssistantPresets = {
                                        Haptics.tick(view)
                                        showAssistantPresets = true
                                    },
                                    onOpenWorkflows = {
                                        Haptics.tick(view)
                                        showWorkflowSheet = true
                                    },
                                    compact = compactHeight,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = this@BoxWithConstraints.maxHeight),
                                )
                            }
                        }
                    } else {
                        val openMarkdownTable = remember {
                            { headers: List<String>, rows: List<List<String>> ->
                                Haptics.tick(view)
                                fullscreenTableTarget = headers to rows
                            }
                        }
                        CompositionLocalProvider(
                            LocalCodeTheme provides settings.theme.codeTheme,
                            LocalCodeBlockDark provides isDarkSurface,
                            LocalMarkdownRendererTheme provides mdRendererTheme,
                            LocalCodeBlockHeader provides codeBlockHeader,
                            LocalMarkdownTableAction provides openMarkdownTable,
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(22.dp),
                            ) {
                                items(renderItems.size, key = { renderItems[it].stableKey }) { renderIdx ->
                                    val item = renderItems[renderIdx]
                                    val isSearchHit = focusedSearchMsgIdx == renderIdx ||
                                        (highlightedJumpMsgId != null && item.containsMessageId(highlightedJumpMsgId!!))
                                    val hitModifier = if (isSearchHit) {
                                        Modifier
                                            .clip(RoundedCornerShape(14.dp))
                                            .border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
                                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.16f))
                                            .padding(6.dp)
                                    } else {
                                        Modifier
                                    }

                                    val rowMsgIds = remember(item) {
                                        when (item) {
                                            is ChatRenderItem.UserTurn -> listOf(item.message.id)
                                            is ChatRenderItem.AssistantTurn -> item.allMessageIds
                                        }
                                    }
                                    val isRowSelected = selectionMode && rowMsgIds.any { it in selectedMsgIds }
                                    fun toggleRowSelection() {
                                        Haptics.tick(view)
                                        selectedMsgIds = if (isRowSelected) {
                                            selectedMsgIds - rowMsgIds.toSet()
                                        } else {
                                            selectedMsgIds + rowMsgIds
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.Top,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(
                                                if (selectionMode) {
                                                    Modifier
                                                        .clip(RoundedCornerShape(14.dp))
                                                        .background(
                                                            if (isRowSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)
                                                            else Color.Transparent,
                                                        )
                                                        .clickable { toggleRowSelection() }
                                                        .padding(horizontal = 4.dp, vertical = 4.dp)
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                    ) {
                                        if (selectionMode) {
                                            Icon(
                                                imageVector = if (isRowSelected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                                                contentDescription = if (isRowSelected) "已选中" else "未选中",
                                                tint = if (isRowSelected) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                                },
                                                modifier = Modifier
                                                    .padding(top = 8.dp, end = 8.dp)
                                                    .size(22.dp),
                                            )
                                        }
                                        Box(modifier = Modifier.weight(1f)) {
                                            Column(Modifier.fillMaxWidth().then(hitModifier)) {
                                        when (item) {
                                            is ChatRenderItem.UserTurn -> {
                                                val msg = item.message
                                                Column(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalAlignment = Alignment.End,
                                                ) {
                                                    UserBubble(
                                                        msg = msg,
                                                        onLongClick = {
                                                            Haptics.longPress(view)
                                                            openMessageActionSheet(msg)
                                                        },
                                                        onPreviewFile = { previewFile = it },
                                                        searchQuery = if (showInChatSearch) inChatQuery else "",
                                                    )
                                                    if (msg.branches.size > 1) {
                                                        ClaudeUserBranchBar(
                                                            currentIndex = msg.activeBranchIndex,
                                                            totalCount = msg.branches.size,
                                                            enabled = !isBusy,
                                                            onSwitch = { delta ->
                                                                vm.switchUserBranch(msg.id, delta)
                                                            },
                                                            modifier = Modifier.padding(top = 4.dp, end = 4.dp),
                                                        )
                                                    }
                                                }
                                            }

                                            is ChatRenderItem.AssistantTurn -> {
                                                val anchorMsg = item.anchorMessage
                                                val isTurnActive = isCurrentSessionRunning && renderIdx == renderItems.lastIndex
                                                val hasMatchingApproval = pendingApproval?.first?.let { req ->
                                                    item.allToolCalls.any { it.id == req.toolCall.id }
                                                } == true
                                                val isToolOnlyTurn = anchorMsg.content.isBlank() && item.processSteps.isNotEmpty()
                                                val assistantBodyAlpha = if (anchorMsg.excludedFromContext) 0.55f else 1f
                                                val toolOnlyInteraction = remember { MutableInteractionSource() }

                                                Column(
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .then(
                                                            if (isToolOnlyTurn) {
                                                                Modifier.combinedClickable(
                                                                    interactionSource = toolOnlyInteraction,
                                                                    indication = null,
                                                                    onClick = {},
                                                                    onLongClick = {
                                                                        Haptics.longPress(view)
                                                                        openMessageActionSheet(anchorMsg, item)
                                                                    },
                                                                )
                                                            } else Modifier,
                                                        ),
                                                ) {
                                                    MessageContextBadges(
                                                        msg = anchorMsg,
                                                        modifier = Modifier.padding(bottom = 4.dp),
                                                    )

                                                    Column(Modifier.fillMaxWidth().alpha(assistantBodyAlpha)) {
                                                        // 1. 统一思考与工具步骤时间线（无边框内联折叠头 + 1.5dp 左侧细线轨道）
                                                        if (item.processSteps.isNotEmpty() || hasMatchingApproval) {
                                                            val matchedApprovalId = pendingApproval?.first?.toolCall?.id
                                                            LiveClaudeThoughtTimeline(
                                                                turn = item,
                                                                isActiveRun = isTurnActive,
                                                                autoCollapse = settings.theme.autoCollapseThinking,
                                                                pendingApproval = pendingApproval?.first,
                                                                forceExpanded = forceExpandedTimelineLeadId == item.leadMessageId,
                                                                onConsumeForceExpanded = {
                                                                    if (forceExpandedTimelineLeadId == item.leadMessageId) {
                                                                        forceExpandedTimelineLeadId = null
                                                                    }
                                                                },
                                                                onApproveOnce = {
                                                                    Haptics.confirm(view)
                                                                    vm.respondApproval(granted = true, always = false, expectedToolCallId = matchedApprovalId)
                                                                },
                                                                onApproveSession = {
                                                                    Haptics.confirm(view)
                                                                    vm.respondApproval(granted = true, always = true, expectedToolCallId = matchedApprovalId)
                                                                },
                                                                onDeny = {
                                                                    Haptics.reject(view)
                                                                    vm.respondApproval(granted = false, always = false, expectedToolCallId = matchedApprovalId)
                                                                },
                                                                onOpenWorkspaceFile = { path ->
                                                                    scope.launch {
                                                                        val resolved = withContext(Dispatchers.IO) {
                                                                            runCatching {
                                                                                val rootCanon = wsRoot.canonicalFile
                                                                                val candidate = File(path).takeIf { it.isAbsolute }
                                                                                    ?: vm.workspaceRepo.resolve(path)
                                                                                val canon = candidate.canonicalFile
                                                                                val rootPrefix = rootCanon.path.trimEnd(File.separatorChar) + File.separatorChar
                                                                                if (canon.isFile && (canon == rootCanon || canon.path.startsWith(rootPrefix))) {
                                                                                    canon
                                                                                } else {
                                                                                    null
                                                                                }
                                                                            }.getOrNull()
                                                                        }
                                                                        if (resolved != null) {
                                                                            previewFile = resolved
                                                                        } else {
                                                                            vm.toast.value = "文件不存在或超出工作区：$path"
                                                                        }
                                                                    }
                                                                },
                                                                onOpenCheckpointDiff = { relPath -> openCheckpointDiffForPath(relPath) },
                                                            )
                                                        } else if (isTurnActive && anchorMsg.content.isBlank()) {
                                                            Row(
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                                modifier = Modifier.padding(vertical = 4.dp),
                                                            ) {
                                                                ClaudeStarburstMark(size = 16.dp, animate = true)
                                                                Text(
                                                                    text = "正在思考…",
                                                                    style = MaterialTheme.typography.bodySmall,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                )
                                                            }
                                                        } else if (!isTurnActive && anchorMsg.content.isBlank()) {
                                                            Text(
                                                                text = "（已停止生成）",
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                                                modifier = Modifier.padding(vertical = 4.dp),
                                                            )
                                                        }

                                                        // 2. 无边框全宽 Anthropic Serif 正文（边缘通透，无头像挤占，单击无空涟漪）
                                                        if (anchorMsg.content.isNotBlank()) {
                                                            val proseInteraction = remember { MutableInteractionSource() }
                                                            Box(
                                                                Modifier
                                                                    .fillMaxWidth()
                                                                    .combinedClickable(
                                                                        interactionSource = proseInteraction,
                                                                        indication = null,
                                                                        onClick = {},
                                                                        onLongClick = {
                                                                            Haptics.longPress(view)
                                                                            openMessageActionSheet(anchorMsg, item)
                                                                        },
                                                                    ),
                                                            ) {
                                                                MixedMarkdownLatex(
                                                                    text = anchorMsg.content,
                                                                    isStreaming = isTurnActive,
                                                                    textColor = MaterialTheme.colorScheme.onSurface,
                                                                )
                                                            }
                                                            if (isTurnActive) {
                                                                Row(
                                                                    verticalAlignment = Alignment.CenterVertically,
                                                                    modifier = Modifier.padding(top = 6.dp),
                                                                ) {
                                                                    ClaudeStarburstMark(size = 12.dp, animate = true)
                                                                }
                                                            }
                                                        }

                                                        // 3. 异步检测正文中提及的工作区文件胶囊
                                                        val fileDetectText = if (isTurnActive) null else anchorMsg.content
                                                        val assistantFiles by produceState<List<File>>(
                                                            initialValue = emptyList(),
                                                            anchorMsg.id,
                                                            fileDetectText,
                                                            wsRoot,
                                                        ) {
                                                            value = if (!fileDetectText.isNullOrBlank()) {
                                                                withContext(Dispatchers.IO) {
                                                                    WorkspaceFileDetector.detectInAssistantText(fileDetectText, wsRoot)
                                                                }
                                                            } else {
                                                                emptyList()
                                                            }
                                                        }
                                                        if (assistantFiles.isNotEmpty()) {
                                                            ClaudeWorkspaceFileChips(
                                                                files = assistantFiles,
                                                                workspaceRoot = wsRoot,
                                                                onPreview = { previewFile = it },
                                                                modifier = Modifier.padding(top = 8.dp),
                                                            )
                                                        }
                                                    }

                                                    // 4. 极简 Claude 风格类型感知内联成品卡片 v2（聚合整轮全部消息产生的成品）
                                                    val turnArtifacts = remember(item.allMessageIds, artifactsByMsgId) {
                                                        item.allMessageIds.flatMap { artifactsByMsgId[it].orEmpty() }.distinctBy { it.id }
                                                    }
                                                    if (!isTurnActive && turnArtifacts.isNotEmpty()) {
                                                        Column(
                                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                                            modifier = Modifier.padding(top = 10.dp),
                                                        ) {
                                                            turnArtifacts.forEach { art ->
                                                                val versionText = if (art.totalVersions > 1) {
                                                                    "v${art.versionNumber}/${art.totalVersions}"
                                                                } else {
                                                                    "v${art.versionNumber}"
                                                                }
                                                                val artLines = remember(art.id, art.content.length) {
                                                                    if (art.content.isEmpty()) 0 else art.content.count { it == '\n' } + 1
                                                                }
                                                                ClaudeArtifactCard(
                                                                    title = art.title,
                                                                    kindLabel = art.kind.displayLabel,
                                                                    versionLabel = versionText,
                                                                    kind = art.kind,
                                                                    lineCount = artLines,
                                                                    onCopySource = {
                                                                        clipboard.setText(AnnotatedString(art.content))
                                                                        Haptics.tick(view)
                                                                        vm.toast.value = "已复制源码 · ${art.content.length} 字"
                                                                    },
                                                                    onClick = {
                                                                        Haptics.tick(view)
                                                                        adHocArtifactList = null
                                                                        selectedArtifactId = art.id
                                                                        showArtifactStudio = true
                                                                    },
                                                                )
                                                            }
                                                        }
                                                    }

                                                    // 4.5 联网来源引用条（零外部 CDN，本地 Host 首字母暖色微标 + 完整来源弹层）
                                                    val turnWebSources = remember(
                                                        item.leadMessageId,
                                                        anchorMsg.content.length,
                                                        item.allToolCalls.size,
                                                        item.completedToolCount,
                                                    ) {
                                                        extractTurnWebSources(item)
                                                    }
                                                    if (turnWebSources.isNotEmpty()) {
                                                        ClaudeWebSourcesStrip(
                                                            sources = turnWebSources,
                                                            onOpenUrl = { rawUrl ->
                                                                val trimmed = rawUrl.trim()
                                                                if (trimmed.startsWith("http://", ignoreCase = true) ||
                                                                    trimmed.startsWith("https://", ignoreCase = true)
                                                                ) {
                                                                    runCatching {
                                                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)))
                                                                    }.onFailure {
                                                                        vm.toast.value = "无法打开链接"
                                                                    }
                                                                }
                                                            },
                                                            modifier = Modifier.padding(top = 8.dp),
                                                        )
                                                    }

                                                    // 4.6 本轮文件改动摘要条（W24/W25：离主线程计算本轮文件变更 +/- 行数，精准按 checkpointId 看 Diff，一键批量回滚）
                                                    val turnDigest by produceState<TurnFileDigest?>(
                                                        initialValue = null,
                                                        item.leadMessageId,
                                                        isTurnActive,
                                                        item.completedToolCount,
                                                        item.totalToolCount,
                                                        sessionCheckpoints,
                                                    ) {
                                                        if (isTurnActive || item.totalToolCount == 0) {
                                                            value = null
                                                        } else {
                                                            value = withContext(Dispatchers.Default) {
                                                                buildTurnFileDigest(item, sessionCheckpoints)
                                                            }
                                                        }
                                                    }
                                                    val resolvedTurnDigest = turnDigest
                                                    if (resolvedTurnDigest != null && resolvedTurnDigest.files.isNotEmpty()) {
                                                        ClaudeTurnFileDigestBar(
                                                            digest = resolvedTurnDigest,
                                                            onOpenDiff = { relPath, cpId -> openCheckpointDiffForPath(relPath, cpId) },
                                                            onBatchRollback = { ids ->
                                                                val res = vm.rollbackTurnCheckpoints(ids)
                                                                if (res.isSuccess) {
                                                                    checkpointDigestTick++
                                                                }
                                                                res
                                                            },
                                                            modifier = Modifier.padding(top = 8.dp),
                                                        )
                                                    }

                                                    // 5. 极简单色图标操作栏 + 内联版本切换 + 11sp 聚合静默统计行
                                                    if (!isTurnActive && (anchorMsg.content.isNotBlank() || item.totalToolCount > 0)) {
                                                        val statsCaption = remember(
                                                            item.leadMessageId,
                                                            item.totalDurationMs,
                                                            item.totalInputTokens,
                                                            item.totalOutputTokens,
                                                            item.totalCachedTokens,
                                                            anchorMsg.id,
                                                            anchorMsg.totalMs,
                                                            anchorMsg.inputTokens,
                                                            anchorMsg.outputTokens,
                                                            anchorMsg.cachedTokens,
                                                            anchorMsg.firstTokenMs,
                                                            anchorMsg.model,
                                                            session?.modelId,
                                                        ) {
                                                            formatQuietStatsCaption(item, session)
                                                        }
                                                        val hasMultipleVersions = MessageVersionHelper.versionCount(anchorMsg) > 1
                                                        val versionBarSlot: (@Composable () -> Unit)? = if (hasMultipleVersions) {
                                                            {
                                                                MessageVersionBar(
                                                                    currentIndex = anchorMsg.activeVersionIndex,
                                                                    totalCount = MessageVersionHelper.versionCount(anchorMsg),
                                                                    modelLabel = anchorMsg.model.orEmpty().substringAfterLast('/'),
                                                                    enabled = !isBusy,
                                                                    onPrev = {
                                                                        if (speakingMsgId == anchorMsg.id) ttsSpeaker.stop()
                                                                        vm.switchMessageVersion(anchorMsg.id, -1)
                                                                    },
                                                                    onNext = {
                                                                        if (speakingMsgId == anchorMsg.id) ttsSpeaker.stop()
                                                                        vm.switchMessageVersion(anchorMsg.id, +1)
                                                                    },
                                                                    onDeleteVersion = {
                                                                        if (speakingMsgId == anchorMsg.id) ttsSpeaker.stop()
                                                                        vm.deleteActiveMessageVersion(anchorMsg.id)
                                                                    },
                                                                    onCompareVersions = { openVersionDiffFor(anchorMsg) },
                                                                )
                                                            }
                                                        } else null

                                                        ClaudeAssistantActionBar(
                                                            isBookmarked = anchorMsg.id in bookmarkedMsgIds,
                                                            isSpeaking = speakingMsgId == anchorMsg.id,
                                                            canRegen = !isBusy,
                                                            statsCaption = statsCaption,
                                                            onCopy = {
                                                                if (anchorMsg.content.isNotBlank()) {
                                                                    clipboard.setText(AnnotatedString(anchorMsg.content))
                                                                    Haptics.tick(view)
                                                                    vm.toast.value = "已复制 · ${anchorMsg.content.length} 字"
                                                                } else {
                                                                    vm.toast.value = "该轮回复无正文可复制"
                                                                }
                                                            },
                                                            onRegenerate = {
                                                                Haptics.tick(view)
                                                                vm.regenerateFrom(anchorMsg.id)
                                                            },
                                                            onToggleBookmark = {
                                                                session?.let { s ->
                                                                    Haptics.tick(view)
                                                                    vm.toggleBookmark(s, anchorMsg)
                                                                }
                                                            },
                                                            onToggleSpeak = {
                                                                val wasSpeaking = speakingMsgId == anchorMsg.id
                                                                if (!wasSpeaking && TtsSpeaker.stripForSpeech(anchorMsg.content).isBlank()) {
                                                                    vm.toast.value = "该消息无可朗读正文"
                                                                } else {
                                                                    ttsSpeaker.toggle(anchorMsg.id, anchorMsg.content)
                                                                }
                                                            },
                                                            onMore = {
                                                                Haptics.tick(view)
                                                                openMessageActionSheet(anchorMsg, item)
                                                            },
                                                            versionBar = versionBarSlot,
                                                            modifier = Modifier.padding(top = 6.dp),
                                                        )

                                                        // 5.5 零令牌本地后续问题建议（仅最新一轮已完成且空闲的助手回复下方显示，点击直发，长按回填，× 可关）
                                                        val isLatestIdleAssistantTurn = renderIdx == renderItems.lastIndex &&
                                                            !isRunning &&
                                                            !isBusy &&
                                                            pendingApproval == null &&
                                                            anchorMsg.content.isNotBlank() &&
                                                            dismissedFollowUpLeadId != item.leadMessageId
                                                        if (isLatestIdleAssistantTurn) {
                                                            val followUps = remember(
                                                                item.leadMessageId,
                                                                anchorMsg.content.length,
                                                                turnDigest?.files?.size ?: 0,
                                                                turnWebSources.size,
                                                            ) {
                                                                FollowUpSuggestionEngine.suggest(
                                                                    turn = item,
                                                                    hasFileChanges = turnDigest?.files?.isNotEmpty() == true,
                                                                    hasWebSources = turnWebSources.isNotEmpty(),
                                                                )
                                                            }
                                                            if (followUps.isNotEmpty()) {
                                                                ClaudeFollowUpChipsRow(
                                                                    suggestions = followUps,
                                                                    onSend = { suggestion ->
                                                                        Haptics.tick(view)
                                                                        dismissedFollowUpLeadId = item.leadMessageId
                                                                        autoFollow = true
                                                                        submitCurrentDraft(
                                                                            overrideText = suggestion,
                                                                            overrideAttachments = emptyList(),
                                                                            clearComposer = false,
                                                                        )
                                                                    },
                                                                    onPrefill = { suggestion ->
                                                                        Haptics.tick(view)
                                                                        input = suggestion
                                                                    },
                                                                    onDismiss = {
                                                                        Haptics.tick(view)
                                                                        dismissedFollowUpLeadId = item.leadMessageId
                                                                    },
                                                                    modifier = Modifier.padding(top = 8.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        // 可逆上下文分割线（按归并项准确落位，绝不跨界合并）
                                        if (item.showBoundaryAfter) {
                                            ContextBoundaryDivider(
                                                onRestore = { vm.clearContextBoundary() },
                                            )
                                        }
                                            }
                                            if (selectionMode) {
                                                Box(
                                                    modifier = Modifier
                                                        .matchParentSize()
                                                        .clickable(
                                                            interactionSource = remember { MutableInteractionSource() },
                                                            indication = null,
                                                        ) { toggleRowSelection() },
                                                )
                                            }
                                        }
                                    }
                                }
                                if (activeArena != null) {
                                    item(key = "model-arena-card") {
                                        ModelArenaCard(
                                            state = activeArena,
                                            onAdopt = { idx ->
                                                Haptics.confirm(view)
                                                vm.adoptArenaSlot(idx, forkOther = false)
                                            },
                                            onAdoptAndFork = { idx ->
                                                Haptics.confirm(view)
                                                vm.adoptArenaSlot(idx, forkOther = true)
                                            },
                                            onStop = {
                                                Haptics.tick(view)
                                                vm.stopArena()
                                            },
                                            onDismiss = { vm.clearArena() },
                                            onCompareDiff = if (activeArena.slots.size >= 2) {
                                                {
                                                    val slotA = activeArena.slots[0]
                                                    val slotB = activeArena.slots[1]
                                                    if (slotA.content.isNotBlank() && slotB.content.isNotBlank()) {
                                                        Haptics.tick(view)
                                                        val labelA = "A · ${slotA.modelId.substringAfterLast('/').ifBlank { slotA.modelId }}"
                                                        val labelB = "B · ${slotB.modelId.substringAfterLast('/').ifBlank { slotB.modelId }}"
                                                        replyDiffTarget = ReplyDiffTarget(
                                                            title = "双模型回复对比",
                                                            leftLabel = labelA,
                                                            leftText = slotA.content,
                                                            rightLabel = labelB,
                                                            rightText = slotB.content,
                                                        )
                                                    }
                                                }
                                            } else {
                                                null
                                            },
                                        )
                                    }
                                }
                                item(key = "bottom-anchor") {
                                    Spacer(Modifier.height(1.dp))
                                }
                            }
                        }
                    }

                    // 回到底部悬浮按钮（仅在真正上滑远离底部时显示，避免短回复呼出键盘时误遮追问建议条）
                    if (showScrollToBottomFab && bottomAnchorIndex > 0 && pendingApproval == null && !showAutocompletePopup) {
                        SmallFloatingActionButton(
                            onClick = {
                                autoFollow = true
                                scope.launch {
                                    runCatching { listState.animateScrollToItem(bottomAnchorIndex) }
                                }
                            },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            shape = CircleShape,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                        ) {
                            Icon(Icons.Filled.KeyboardArrowDown, "回到底部")
                        }
                    }
                }

                // W4-1 & #61 P1-A 内联异常/中断恢复条（首包前停止隐藏「继续生成」，直接高亮「重试本轮」+「换模型重试」）
                val activeFailure = lastRunFailure?.takeIf { !isBusy && (session == null || it.sessionId == session?.id) }
                if (activeFailure != null) {
                    val retryMsgId = activeFailure.msgId
                        ?: messages.lastOrNull { it.role == "user" || it.role == "assistant" }?.id
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.88f),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.ErrorOutline,
                                    null,
                                    Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    activeFailure.reason.ifBlank { "回复生成中断" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { vm.clearLastRunFailure() },
                                    modifier = Modifier.size(26.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        "忽略提示",
                                        Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (activeFailure.hasPartialOutput) {
                                    Button(
                                        onClick = {
                                            Haptics.tick(view)
                                            vm.continueLastTurn()
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier.height(32.dp),
                                    ) {
                                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("继续生成", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                if (retryMsgId != null) {
                                    val triggerRetry = {
                                        Haptics.tick(view)
                                        vm.clearLastRunFailure()
                                        val target = messages.firstOrNull { it.id == retryMsgId }
                                        if (target?.role == "user") vm.resendFrom(retryMsgId)
                                        else vm.regenerateFrom(retryMsgId)
                                    }
                                    if (!activeFailure.hasPartialOutput) {
                                        Button(
                                            onClick = triggerRetry,
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            modifier = Modifier.height(32.dp),
                                        ) {
                                            Icon(Icons.Filled.Replay, null, Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("重试本轮", style = MaterialTheme.typography.labelSmall)
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = triggerRetry,
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                            ),
                                            border = BorderStroke(
                                                1.dp,
                                                MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.5f),
                                            ),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.height(32.dp),
                                        ) {
                                            Text("重试本轮", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            vm.clearLastRunFailure()
                                            regenModelTargetMsgId = retryMsgId
                                            showModelPicker = true
                                        },
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                        ),
                                        border = BorderStroke(
                                            1.dp,
                                            MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.5f),
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(32.dp),
                                    ) {
                                        Text("换模型重试", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }

                // 删除会话撤销条（支持单项与批量删除一键恢复）
                if (deletedSessionsForUndo.isNotEmpty()) {
                    val deletedBatch = deletedSessionsForUndo
                    val deletedLabel = if (deletedBatch.size == 1) {
                        "已删除「${deletedBatch.first().title.ifBlank { "新会话" }}」"
                    } else {
                        "已批量删除 ${deletedBatch.size} 个会话"
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        ) {
                            Text(
                                deletedLabel,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    if (deletedBatch.size == 1) {
                                        vm.restoreDeletedSession(deletedBatch.first())
                                    } else {
                                        vm.restoreDeletedSessions(deletedBatch)
                                    }
                                    deletedSessionsForUndo = emptyList()
                                    Haptics.confirm(view)
                                    vm.toast.value = if (deletedBatch.size == 1) "已恢复会话" else "已恢复 ${deletedBatch.size} 个会话"
                                },
                            ) {
                                Text("撤销", color = MaterialTheme.colorScheme.inversePrimary)
                            }
                            IconButton(
                                onClick = { deletedSessionsForUndo = emptyList() },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Filled.Close, "关闭", Modifier.size(16.dp))
                            }
                        }
                    }
                }

                // 正在朗读控制条
                if (speakingMsgId != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.VolumeUp,
                                null,
                                Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.tertiary,
                            )
                            Text(
                                "正在朗读回复",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            val rateLabel = TtsPreferencesHelper.formatRate(speechRate)
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable {
                                        val nextRate = TtsPreferencesHelper.nextRate(speechRate)
                                        ttsSpeaker.setRate(nextRate)
                                        vm.updateTtsPrefs(rate = nextRate)
                                    },
                            ) {
                                Text(
                                    rateLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = Mono,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            TextButton(
                                onClick = { ttsSpeaker.stop() },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text("停止", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                // 跨会话/孤立待审批兜底判断（防止切换会话或内联卡片未出现时审批死锁）
                val pendingReq = pendingApproval?.first
                val hasInlineApprovalInActiveList = pendingReq != null && renderItems.any { item ->
                    item is ChatRenderItem.AssistantTurn && item.allToolCalls.any { it.id == pendingReq.toolCall.id }
                }
                val isApprovalInOtherSession = pendingReq != null &&
                    activeRunningSessionId != null &&
                    activeRunningSessionId != session?.id
                val runningOtherSessionTitle = remember(sessions, activeRunningSessionId, isApprovalInOtherSession) {
                    if (activeRunningSessionId != null && activeRunningSessionId != session?.id) {
                        sessions.firstOrNull { it.id == activeRunningSessionId }?.title?.ifBlank { "后台会话" } ?: "后台会话"
                    } else null
                }

                val showFallbackApproval = pendingReq != null && (!hasInlineApprovalInActiveList || !nearBottom)

                // 实时 Agent 执行状态胶囊（兜底审批条展示期间自动隐藏，避免双重横幅叠压）
                if (isRunning && !showFallbackApproval) {
                    val lastAssistant = messages.lastOrNull { it.role == "assistant" }
                    val activeToolName = lastAssistant?.toolCalls?.lastOrNull { tc ->
                        val st = toolResults[tc.id]?.toolStatus
                        st == null || st == ToolStatus.RUNNING || st == ToolStatus.PENDING || st == ToolStatus.AWAITING_APPROVAL
                    }?.name
                    val statusLabel = when {
                        !retryStatus.isNullOrBlank() -> retryStatus!!
                        pendingReq != null -> "等待审批 · ${pendingReq.toolCall.name}"
                        !activeToolName.isNullOrBlank() -> "执行工具 · $activeToolName"
                        !lastAssistant?.thinking.isNullOrBlank() && lastAssistant?.content.isNullOrBlank() -> "深度思考中"
                        else -> "正在生成回复"
                    }
                    val capsuleJumpAction: (() -> Unit)? = when {
                        activeRunningSessionId != null && activeRunningSessionId != session?.id -> {
                            {
                                Haptics.tick(view)
                                val targetSid = activeRunningSessionId!!
                                vm.chatScrollMap.remove(targetSid)
                                vm.openSession(targetSid)
                            }
                        }
                        pendingReq != null -> {
                            {
                                Haptics.tick(view)
                                val matchIdx = renderItems.indexOfFirst { item ->
                                    item is ChatRenderItem.AssistantTurn && item.allToolCalls.any { it.id == pendingReq.toolCall.id }
                                }
                                scope.launch {
                                    val scrollTarget = if (matchIdx >= 0) matchIdx else bottomAnchorIndex
                                    if (scrollTarget >= 0) runCatching { listState.animateScrollToItem(scrollTarget) }
                                }
                            }
                        }
                        else -> null
                    }
                    AgentRunningCapsule(
                        statusLabel = statusLabel,
                        onClick = capsuleJumpAction,
                        onStop = {
                            Haptics.tick(view)
                            userStoppedActiveRun = true
                            vm.stop()
                        },
                    )
                }

                // 粘性兜底权限审批条：待审批属于后台会话、未落入可视流、或当前会话已上滑离开底部时立刻展示审批与定位操作
                if (showFallbackApproval && pendingReq != null) {
                    val jumpToApprovalAction: (() -> Unit)? = when {
                        isApprovalInOtherSession && activeRunningSessionId != null -> {
                            {
                                Haptics.tick(view)
                                val targetSid = activeRunningSessionId!!
                                vm.chatScrollMap.remove(targetSid)
                                vm.openSession(targetSid)
                            }
                        }
                        hasInlineApprovalInActiveList && !nearBottom -> {
                            {
                                Haptics.tick(view)
                                autoFollow = true
                                val matchIdx = renderItems.indexOfFirst { item ->
                                    item is ChatRenderItem.AssistantTurn && item.allToolCalls.any { it.id == pendingReq.toolCall.id }
                                }
                                scope.launch {
                                    val scrollTarget = if (matchIdx >= 0) matchIdx else bottomAnchorIndex
                                    if (scrollTarget >= 0) runCatching { listState.animateScrollToItem(scrollTarget) }
                                }
                            }
                        }
                        else -> null
                    }
                    FallbackApprovalBar(
                        req = pendingReq,
                        otherSessionTitle = if (isApprovalInOtherSession) runningOtherSessionTitle else null,
                        jumpLabel = if (isApprovalInOtherSession) "跳转会话" else "定位审批",
                        onJumpToSession = jumpToApprovalAction,
                        onApproveOnce = {
                            Haptics.confirm(view)
                            vm.respondApproval(granted = true, always = false, expectedToolCallId = pendingReq.toolCall.id)
                        },
                        onApproveSession = {
                            Haptics.confirm(view)
                            vm.respondApproval(granted = true, always = true, expectedToolCallId = pendingReq.toolCall.id)
                        },
                        onDeny = {
                            Haptics.reject(view)
                            vm.respondApproval(granted = false, always = false, expectedToolCallId = pendingReq.toolCall.id)
                        },
                    )
                }

                // W21/W22 统一 `/` 命令面板（命令/模板/工作流/技能）与 `@` 上下文引用浮层（文件/记忆/知识库）
                val atActive = showAutocompletePopup && !isSlashAutocomplete && atMatch != null
                val workspaceCandidates by produceState<List<WorkspaceRepo.Entry>>(
                    initialValue = emptyList(),
                    atActive,
                    settings.workspaceDir,
                    wsRoot.absolutePath,
                ) {
                    value = if (atActive) {
                        withContext(Dispatchers.IO) { listWorkspaceFilesRecursive(wsRoot, maxDepth = 4, maxFiles = 200) }
                    } else {
                        emptyList()
                    }
                }
                val atMemories by produceState<List<MemoryEntry>>(
                    initialValue = emptyList(),
                    atActive,
                    context,
                ) {
                    value = if (atActive) {
                        withContext(Dispatchers.IO) { runCatching { MemoryRepo(context).list() }.getOrDefault(emptyList()) }
                    } else {
                        emptyList()
                    }
                }
                val slashPaletteDefs = remember {
                    SlashCommands.definitions.map { SlashCommandItem(it.name, it.desc, it.takesArg) }
                }
                val palettePromptTemplates = remember(settings.promptTemplates) {
                    settings.promptTemplates + BUILTIN_PROMPT_TEMPLATES
                }
                if (showAutocompletePopup) {
                    ComposerAutocompletePopup(
                        input = input,
                        atMatch = atMatch,
                        slashCommands = slashPaletteDefs,
                        promptTemplates = palettePromptTemplates,
                        starterRecipes = PromptVariableEngine.STARTER_AGENT_RECIPES,
                        workflowMacros = workflowMacros,
                        installedSkills = installedSkills,
                        workspaceFiles = workspaceCandidates,
                        memories = atMemories,
                        formatSize = { vm.workspaceRepo.formatSize(it) },
                        onSelectSlashCommand = { cmd ->
                            when (cmd.name.lowercase(Locale.ROOT)) {
                                "/macro" -> {
                                    input = ""
                                    Haptics.tick(view)
                                    showWorkflowSheet = true
                                }
                                "/prompt" -> {
                                    input = ""
                                    Haptics.tick(view)
                                    showTemplates = true
                                }
                                else -> if (cmd.takesArg) {
                                    input = "${cmd.name} "
                                } else {
                                    input = cmd.name
                                    submitCurrentDraft(cmd.name, emptyList(), clearComposer = true)
                                }
                            }
                        },
                        onSelectTemplate = { title, tpl, launchArena ->
                            input = ""
                            Haptics.tick(view)
                            triggerTemplateOrRecipe(title = title, template = tpl, launchArena = launchArena)
                        },
                        onSelectWorkflow = { macro ->
                            input = ""
                            Haptics.tick(view)
                            val needsFill = macro.steps.any { PromptVariableEngine.hasInteractiveVariables(it.promptTemplate) }
                            if (!isBusy && !needsFill) {
                                vm.runWorkflowMacro(macro, emptyMap())
                            } else {
                                showWorkflowSheet = true
                            }
                        },
                        onSelectSkill = { skill ->
                            Haptics.tick(view)
                            input = "/${skill.name} "
                        },
                        onSelectWorkspaceFile = { entry, replaceRange ->
                            val isImg = entry.file.extension.lowercase(Locale.ROOT) in IMAGE_EXTENSIONS
                            val safeStart = replaceRange.first.coerceIn(0, input.length)
                            val prefixChar = if (safeStart < input.length && input[safeStart].isWhitespace()) {
                                input[safeStart].toString()
                            } else ""
                            val refToken = "@${entry.relativePath} "
                            input = input.substring(0, safeStart) + prefixChar + refToken
                            val att = ChatAttachment(
                                label = entry.name,
                                relPath = entry.relativePath,
                                file = entry.file,
                                isImage = isImg,
                            )
                            attachments = (attachments.filterNot { it.relPath == att.relPath } + att)
                            Haptics.tick(view)
                        },
                        onSelectMemory = { entry, replaceRange ->
                            val safeStart = replaceRange.first.coerceIn(0, input.length)
                            val prefixChar = if (safeStart < input.length && input[safeStart].isWhitespace()) {
                                input[safeStart].toString()
                            } else ""
                            val cleanVal = entry.content.replace('\n', ' ').trim().take(240)
                            val memToken = "[引用记忆: ${entry.key}] $cleanVal "
                            input = input.substring(0, safeStart) + prefixChar + memToken
                            Haptics.tick(view)
                        },
                        onPinKnowledgeFile = { entry, replaceRange ->
                            val safeStart = replaceRange.first.coerceIn(0, input.length)
                            val prefixChar = if (safeStart < input.length && input[safeStart].isWhitespace()) {
                                input[safeStart].toString()
                            } else ""
                            input = (input.substring(0, safeStart) + prefixChar).trimEnd()
                            Haptics.confirm(view)
                            vm.pinWorkspaceFileAndEnableRag(entry.relativePath)
                        },
                        onDismiss = {
                            dismissedAutocompleteToken = activeAutocompleteToken
                        },
                    )
                }

                // 可折叠、可关闭的主界面迷你终端窗（独立子 Composable 订阅 TerminalFeed，隔离主树重组）
                MiniTerminalStrip(isRunning = isRunning)

                // W15 / W16 智能费用预算软预警横幅（按「日期 + 预警等级」记忆忽略，80% 忽略后升至 100% 超额仍会提醒）
                val todayBudgetKey = remember(costBudgetStatus) { CostBudgetEvaluator.localDateKey() }
                val budgetDismissToken = "$todayBudgetKey:${costBudgetStatus.level.name}"
                if ((costBudgetStatus.level == CostBudgetLevel.WARNING_80 ||
                        costBudgetStatus.level == CostBudgetLevel.EXCEEDED) &&
                    dismissedBudgetDateKey != budgetDismissToken
                ) {
                    CostBudgetAlertBanner(
                        status = costBudgetStatus,
                        onOpenStats = {
                            Haptics.tick(view)
                            vm.navRequest.value = "stats"
                        },
                        onDismissToday = {
                            Haptics.tick(view)
                            dismissedBudgetDateKey = budgetDismissToken
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                // W12-1 / W13 多步工作流执行进度 / 异常横幅（按目标会话隔离错误态，后台会话运行提供一键跳转）
                val wfSessionId = workflowRunState.sessionId
                val isWfInOtherSession = wfSessionId.isNotBlank() && wfSessionId != session?.id
                val showWorkflowHud = workflowRunState.isRunning ||
                    (!workflowRunState.error.isNullOrBlank() && !isWfInOtherSession)
                if (showWorkflowHud) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        WorkflowRunHudBanner(
                            state = workflowRunState,
                            onStop = {
                                Haptics.tick(view)
                                if (workflowRunState.isRunning) {
                                    if (!isWfInOtherSession) {
                                        userStoppedActiveRun = true
                                    }
                                    vm.stopWorkflowMacro()
                                } else {
                                    vm.dismissWorkflowRunError()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (workflowRunState.isRunning && isWfInOtherSession) {
                            val wfTargetTitle = remember(sessions, wfSessionId) {
                                sessions.firstOrNull { it.id == wfSessionId }?.title?.ifBlank { "工作流会话" } ?: "另一会话"
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                                ) {
                                    Text(
                                        text = "后台运行于会话「$wfTargetTitle」",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = {
                                            Haptics.tick(view)
                                            vm.openSession(wfSessionId)
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "切换查看",
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 输入栏（含 W4-5 长粘贴转附件 chip；上下文占比严格尊重 contextBoundaryMsgId）
                val ctxUsedPct = remember(messages, session?.contextBoundaryMsgId, session?.contextOverride, curModelId) {
                    val ctxMax = (session?.contextOverride ?: 0).takeIf { it > 0 }
                        ?: ModelRegistry.lookup(curModelId).contextLength
                        ?: 128_000
                    val boundaryId = session?.contextBoundaryMsgId
                    val activeMessages = if (!boundaryId.isNullOrBlank()) {
                        val bIdx = messages.indexOfFirst { it.id == boundaryId }
                        if (bIdx >= 0) messages.subList(bIdx + 1, messages.size) else messages
                    } else {
                        messages
                    }
                    val includedMessages = activeMessages.filterNot { it.excludedFromContext }
                    val est = (includedMessages.sumOf { (it.content.length / 2.5).toLong() + it.toolCalls.size * 50 }) * 100 / ctxMax
                    est.toInt().coerceIn(0, 100)
                }
                val isLongPaste = input.length > 2000
                val pasteFileName = remember(isLongPaste) {
                    "paste_${SimpleDateFormat("HHmmss", Locale.US).format(Date())}.txt"
                }

                val activeToolProfileLabel = remember(session?.toolProfile) {
                    session?.toolProfile
                        ?.takeIf { it.isNotBlank() }
                        ?.let { ToolsetProfiles.findById(it)?.id?.label ?: it }
                        .orEmpty()
                }
                val activeQueuedPrompts = remember(queuedPromptsBySession, session?.id) {
                    session?.id?.let { queuedPromptsBySession[it] }.orEmpty()
                }

                if (selectionMode) {
                    val selectedChronological = remember(messages, selectedMsgIds) {
                        messages.filter { it.id in selectedMsgIds }
                    }
                    val allSelectedExcluded = selectedChronological.isNotEmpty() &&
                        selectedChronological.all { it.excludedFromContext }
                    MessageSelectionBatchBar(
                        selectedCount = selectedTurnCount,
                        allSelectedExcluded = allSelectedExcluded,
                        onCopyMerged = {
                            val merged = selectedChronological
                                .filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }
                                .joinToString("\n\n") { m ->
                                    val roleTag = if (m.role == "user") "【用户】" else "【助手】"
                                    "$roleTag\n${m.content.trim()}"
                                }
                            if (merged.isBlank()) {
                                vm.toast.value = "所选消息无可复制文本"
                            } else {
                                clipboard.setText(AnnotatedString(merged))
                                Haptics.confirm(view)
                                vm.toast.value = "已合并复制 $selectedTurnCount 条对话"
                                exitSelectionMode()
                            }
                        },
                        onExportSelected = {
                            val curSess = session
                            if (curSess != null && selectedChronological.isNotEmpty()) {
                                exportCustomSession = curSess.copy(messages = selectedChronological)
                                exportSingleMsg = null
                                showExportSheet = true
                                exitSelectionMode()
                            }
                        },
                        onToggleExclude = {
                            val sid = session?.id
                            if (sid != null && selectedMsgIds.isNotEmpty()) {
                                val nextExcluded = !allSelectedExcluded
                                vm.excludeMessagesFromContext(sid, selectedMsgIds, nextExcluded)
                                Haptics.confirm(view)
                                vm.toast.value = if (nextExcluded) {
                                    "已将 $selectedTurnCount 条对话排除出上下文"
                                } else {
                                    "已将 $selectedTurnCount 条对话恢复纳入上下文"
                                }
                                exitSelectionMode()
                            }
                        },
                        onDelete = {
                            if (selectedMsgIds.isNotEmpty()) {
                                showBatchDeleteConfirm = true
                            }
                        },
                    )
                } else {
                    if (activeQueuedPrompts.isNotEmpty()) {
                        QueuedPromptStrip(
                            queuedPrompts = activeQueuedPrompts,
                            isRunning = isCurrentSessionRunning,
                            onSteer = { pid ->
                                val sid = session?.id ?: return@QueuedPromptStrip
                                if (vm.steerActiveRun(sid, pid)) {
                                    Haptics.confirm(view)
                                    vm.toast.value = "已插入实时引导"
                                } else {
                                    vm.toast.value = "当前未处于执行中，暂无法实时引导"
                                }
                            },
                            onEdit = { pid ->
                                val sid = session?.id ?: return@QueuedPromptStrip
                                val popped = vm.popQueuedPromptForEdit(sid, pid)
                                if (popped != null) {
                                    if (popped.text.isNotBlank()) {
                                        input = if (input.isBlank()) popped.text else "$input\n${popped.text}"
                                    }
                                    if (popped.attachments.isNotEmpty()) {
                                        scope.launch {
                                            val restored = withContext(Dispatchers.IO) {
                                                popped.attachments.mapNotNull { rel ->
                                                    val f = vm.workspaceRepo.resolve(rel)
                                                    if (f.exists() && f.isFile) {
                                                        ChatAttachment(
                                                            label = f.name,
                                                            relPath = rel,
                                                            file = f,
                                                            isImage = f.extension.lowercase() in IMAGE_EXTENSIONS,
                                                        )
                                                    } else null
                                                }
                                            }
                                            if (restored.isNotEmpty() && session?.id == sid) {
                                                val mergedMap = LinkedHashMap<String, ChatAttachment>()
                                                attachments.forEach { mergedMap[it.relPath] = it }
                                                restored.forEach { mergedMap[it.relPath] = it }
                                                attachments = mergedMap.values.toList()
                                            }
                                        }
                                    }
                                }
                            },
                            onRemove = { pid ->
                                val sid = session?.id ?: return@QueuedPromptStrip
                                vm.removeQueuedPrompt(sid, pid)
                            },
                        )
                    }
                    preEnhanceDraft?.let { (origDraft, modeLabel) ->
                        PromptEnhanceUndoChip(
                            modeLabel = modeLabel,
                            onUndo = {
                                input = origDraft
                                preEnhanceDraft = null
                                vm.toast.value = "已还原润色前草稿"
                            },
                            onDismiss = { preEnhanceDraft = null },
                        )
                    }
                    InputBar(
                        value = input,
                        onValueChange = { next ->
                            input = next
                            if (next.isBlank()) preEnhanceDraft = null
                        },
                        onSend = {
                            autoFollow = true
                            submitCurrentDraft()
                        },
                        onStop = {
                            Haptics.tick(view)
                            when {
                                workflowRunState.isRunning -> {
                                    if (workflowRunState.sessionId.isBlank() || workflowRunState.sessionId == session?.id) {
                                        userStoppedActiveRun = true
                                    }
                                    vm.stopWorkflowMacro()
                                }
                                isArenaRunning -> vm.stopArena()
                                else -> {
                                    userStoppedActiveRun = true
                                    vm.stop()
                                }
                            }
                        },
                        running = isBusy,
                        modelId = curModelId,
                        modelLabel = modelLabel,
                        curCtx = session?.contextOverride ?: vm.pendingContext,
                        effort = settings.reasoningEffort,
                        modelMaxCtx = modelMaxCtx,
                        onCtx = { vm.setSessionContext(it) },
                        onCompact = { vm.compactSessionNow() },
                        usageOutTokens = (messages.lastOrNull()?.outputTokens ?: 0L).toInt(),
                        ctxUsedPct = ctxUsedPct,
                        onEffort = { vm.saveSettings { s2 -> s2.copy(reasoningEffort = it) } },
                        onPickModel = { regenModelTargetMsgId = null; showModelPicker = true },
                        onAttach = { fileAttachPicker.launch("*/*") },
                        webSearch = session?.webSearch == true,
                        onToggleWebSearch = {
                            Haptics.tick(view)
                            vm.toggleSessionFlag("webSearch")
                            val next = !(session?.webSearch == true)
                            vm.toast.value = if (next) "已开启本会话联网搜索" else "已关闭本会话联网搜索"
                        },
                        attachments = attachments,
                        onRemoveAttachment = { rel ->
                            attachments = attachments.filterNot { it.relPath == rel }
                        },
                        onOpenTemplates = { showTemplates = true },
                        reasoningExpanded = showReasoningBar,
                        onToggleReasoning = {
                            Haptics.tick(view)
                            showReasoningBar = !showReasoningBar
                        },
                        showSavePasteChip = isLongPaste,
                        pasteSuggestedName = pasteFileName,
                        onSavePasteAsAttachment = {
                            val contentToSave = input
                            val fname = pasteFileName
                            scope.launch {
                                val res = withContext(Dispatchers.IO) { vm.workspaceRepo.writeTextFile(fname, contentToSave) }
                                res.onSuccess { entry ->
                                    val att = ChatAttachment(
                                        label = entry.name,
                                        relPath = entry.relativePath,
                                        file = entry.file,
                                        isImage = false,
                                    )
                                    attachments = (attachments.filterNot { it.relPath == att.relPath } + att)
                                    input = ""
                                    preEnhanceDraft = null
                                    Haptics.confirm(view)
                                    vm.toast.value = "已保存为附件：${entry.name}"
                                }.onFailure { err ->
                                    Haptics.reject(view)
                                    vm.toast.value = "保存附件失败：${err.message}"
                                }
                            }
                        },
                        onOpenContextInspector = {
                            Haptics.tick(view)
                            showContextInspector = true
                        },
                        onAnnotateAttachment = { att ->
                            if (att.isImage && att.file != null) {
                                Haptics.tick(view)
                                annotatingAttachment = att
                            }
                        },
                        onStartArena = if (availableArenaSlots.size >= 2) {
                            {
                                if (!isBusy) {
                                    arenaPrefillPrompt = input.trim()
                                    showArenaPicker = true
                                }
                            }
                        } else null,
                        workspaceRagEnabled = session?.workspaceRagEnabled == true,
                        onOpenKnowledgeBase = {
                            Haptics.tick(view)
                            showKnowledgeBase = true
                        },
                        sessionEffortOverride = session?.reasoningEffortOverride,
                        thinkingBudgetOverride = session?.thinkingBudgetOverride,
                        onSessionEffortOverride = { overrideVal ->
                            Haptics.tick(view)
                            vm.setSessionReasoningEffort(overrideVal)
                        },
                        modelDisplayName = curModelId.substringAfterLast('/'),
                        onModelClick = {
                            Haptics.tick(view)
                            regenModelTargetMsgId = null
                            showModelPicker = true
                        },
                        onOpenWorkflows = {
                            Haptics.tick(view)
                            showWorkflowSheet = true
                        },
                        onOpenToolProfile = {
                            Haptics.tick(view)
                            showSessionSettings = true
                        },
                        activeToolProfileLabel = activeToolProfileLabel,
                        onPickGallery = { imageAttachPicker.launch("image/*") },
                        onTakePhoto = { launchCameraCapture() },
                        onPickWorkspaceFile = { fileAttachPicker.launch("*/*") },
                        onSendHighReasoning = {
                            Haptics.confirm(view)
                            autoFollow = true
                            submitCurrentDraft(oneShotReasoningEffort = "high")
                        },
                        onEnqueue = run {
                            val enqueueSessionId = session?.id
                            if (isCurrentSessionRunning && enqueueSessionId != null) {
                                {
                                    val textToQueue = input.trim()
                                    val attPaths = attachments.map { it.relPath }
                                    if (textToQueue.isNotBlank() || attPaths.isNotEmpty()) {
                                        val added = vm.enqueuePrompt(enqueueSessionId, textToQueue, attPaths)
                                        if (added) {
                                            Haptics.confirm(view)
                                            input = ""
                                            attachments = emptyList()
                                            preEnhanceDraft = null
                                            vm.toast.value = "已加入发送队列"
                                        } else {
                                            Haptics.reject(view)
                                            vm.toast.value = "队列已满（最多 5 条）"
                                        }
                                    }
                                }
                            } else {
                                null
                            }
                        },
                        isEnhancing = isEnhancingPrompt,
                        selectedEnhanceMode = selectedEnhanceMode,
                        onSelectEnhanceMode = { mode -> selectedEnhanceMode = mode },
                        onEnhancePrompt = {
                            val reqRaw = input
                            val reqSessionId = session?.id
                            if (reqRaw.trim().length >= 4 && !isBusy) {
                                val modeNow = selectedEnhanceMode
                                vm.enhancePrompt(reqRaw, modeNow) { res ->
                                    if (session?.id != reqSessionId || input != reqRaw) return@enhancePrompt
                                    res.onSuccess { improved ->
                                        val cleaned = improved.trim()
                                        if (cleaned.isNotEmpty()) {
                                            preEnhanceDraft = reqRaw to modeNow.label
                                            input = cleaned
                                            Haptics.confirm(view)
                                        }
                                    }.onFailure { err ->
                                        if (err !is CancellationException) {
                                            Haptics.reject(view)
                                            vm.toast.value = err.message ?: "提示词润色失败，请稍后重试"
                                        }
                                    }
                                }
                            }
                        },
                        onCancelEnhance = { vm.cancelEnhancePrompt() },
                    )
                }
            }
        }
    }

    // ============ W4-4 / W18 / W22 4 标签对话大纲弹层（映射原始消息索引到归并后 renderItems 索引） ============
    if (showOutline) {
        SessionOutlineSheet(
            session = session,
            onJumpToMessageIndex = { rawMsgIdx ->
                autoFollow = false
                showOutline = false
                Haptics.tick(view)
                val targetMsgId = messages.getOrNull(rawMsgIdx)?.id
                val targetRenderIdx = if (targetMsgId != null) {
                    renderItems.indexOfFirst { it.containsMessageId(targetMsgId) }
                } else {
                    -1
                }
                if (targetRenderIdx >= 0) {
                    val targetItem = renderItems.getOrNull(targetRenderIdx)
                    if (targetItem is ChatRenderItem.AssistantTurn && targetMsgId != null && targetItem.anchorMessage.id != targetMsgId) {
                        forceExpandedTimelineLeadId = targetItem.leadMessageId
                    }
                    scope.launch { runCatching { listState.animateScrollToItem(targetRenderIdx) } }
                }
            },
            onDismiss = { showOutline = false },
            bookmarkedMsgIds = bookmarkedMsgIds,
            onOpenArtifact = { art ->
                showOutline = false
                Haptics.tick(view)
                adHocArtifactList = if (sessionArtifacts.none { it.id == art.id }) listOf(art) else null
                selectedArtifactId = art.id
                showArtifactStudio = true
            },
        )
    }

    // ============ W4-3 / W22 上下文预算检查器弹层（完整纳入所属项目空间继承的指令/文件/工具方案/RAG） ============
    if (showContextInspector) {
        val activeSess = session ?: ChatSession(id = "empty")
        val inspectorProject = remember(activeSess.folder, settings.projects) {
            vm.resolveProjectForSession(activeSess)
        }
        val effectivePinnedFiles = remember(inspectorProject?.pinnedWorkspaceFiles, activeSess.pinnedWorkspaceFiles) {
            buildList {
                inspectorProject?.pinnedWorkspaceFiles?.forEach { if (it.isNotBlank() && it !in this) add(it) }
                activeSess.pinnedWorkspaceFiles.forEach { if (it.isNotBlank() && it !in this) add(it) }
            }
        }
        val effectiveToolProfile = activeSess.toolProfile.ifBlank { inspectorProject?.defaultToolProfile.orEmpty() }
        val effectiveRagEnabled = activeSess.workspaceRagEnabled || (inspectorProject?.workspaceRagEnabled == true)
        val effectiveSess = remember(activeSess, effectivePinnedFiles, effectiveToolProfile, effectiveRagEnabled) {
            activeSess.copy(
                toolProfile = effectiveToolProfile,
                workspaceRagEnabled = effectiveRagEnabled,
                pinnedWorkspaceFiles = effectivePinnedFiles,
            )
        }
        val budgetReport by produceState<ContextBudgetReport?>(
            initialValue = null,
            effectiveSess,
            inspectorProject,
            settings,
            curModelId,
            wsRoot.absolutePath,
        ) {
            value = withContext(Dispatchers.IO) {
                val rawGlobalPrompt = settings.customSystemPrompt.takeIf { it.isNotBlank() }
                    ?: runCatching {
                        if (settings.jianshangMode) {
                            context.assets.open("jianshang/system_prompt.md").bufferedReader().use { it.readText() }
                        } else ""
                    }.getOrDefault("")
                val baseCore = activeSess.systemPrompt?.takeIf { it.isNotBlank() } ?: rawGlobalPrompt
                val projectInstr = inspectorProject?.instructions?.trim().orEmpty()
                val basePrompt = if (projectInstr.isNotEmpty() && !baseCore.contains("[项目空间指令")) {
                    val section = "\n\n[项目空间指令 · ${inspectorProject!!.name}]\n$projectInstr"
                    if (baseCore.isBlank()) section.trimStart() else baseCore + section
                } else {
                    baseCore
                }
                val memoryText = if (settings.autoInjectMemory) {
                    runCatching { MemoryRepo(context).exportMarkdown().take(MemoryRepo.INJECT_BUDGET_BYTES) }.getOrDefault("")
                } else {
                    ""
                }
                val pinnedBytes = ContextBudgetAnalyzer.computePinnedWorkspaceBytes(
                    workspaceRoot = wsRoot,
                    relPaths = effectivePinnedFiles,
                )
                val effectiveBuiltinCount = ToolsetProfiles.resolveEnabledTools(
                    effectiveToolProfile,
                    settings.enabledTools,
                ).size
                val effectiveExternalCount = if (ToolsetProfiles.allowsExternalTools(effectiveToolProfile)) {
                    settings.customTools.count { it.enabled }
                } else {
                    0
                }
                val modelMeta = ModelRegistry.lookup(curModelId)
                val effectiveWindow = ContextBudgetAnalyzer.resolveEffectiveWindow(effectiveSess, modelMeta.contextLength)
                ContextBudgetAnalyzer.analyze(
                    session = effectiveSess,
                    settings = settings,
                    systemPrompt = basePrompt,
                    memoryText = memoryText,
                    enabledToolCount = effectiveBuiltinCount + effectiveExternalCount,
                    effectiveWindow = effectiveWindow,
                    pinnedWorkspaceBytes = pinnedBytes,
                )
            }
        }
        budgetReport?.let { report ->
            ContextInspectorSheet(
                report = report,
                session = effectiveSess,
                onCompactNow = {
                    vm.compactSessionNow()
                    showContextInspector = false
                },
                onInsertBoundary = { vm.insertContextBoundary() },
                onClearBoundary = { vm.clearContextBoundary() },
                onOpenMemoryVault = {
                    showContextInspector = false
                    vm.settingsPageRequest.value = "memory"
                    vm.navRequest.value = "settings"
                },
                onOpenToolsSettings = {
                    showContextInspector = false
                    vm.settingsPageRequest.value = "tools"
                    vm.navRequest.value = "settings"
                },
                onDismiss = { showContextInspector = false },
                pinnedWorkspaceFiles = effectivePinnedFiles,
                onAddPinnedFile = {
                    showContextInspector = false
                    reopenInspectorAfterPinnedPicker = true
                    showPinnedFilesPicker = true
                },
                onRemovePinnedFile = { rel ->
                    Haptics.tick(view)
                    vm.togglePinWorkspaceFile(rel)
                },
                onSelectToolProfile = { profileId ->
                    Haptics.tick(view)
                    vm.setSessionToolProfile(profileId)
                },
            )
        }
    }

    // ============ W4-5 纯 Compose 图片画笔/框选标注弹窗（零主线程 File.exists / canonicalFile I/O） ============
    LaunchedEffect(annotatingAttachment) {
        val att = annotatingAttachment ?: return@LaunchedEffect
        val srcFile = att.file
        val exists = srcFile != null && withContext(Dispatchers.IO) { srcFile.exists() && srcFile.isFile }
        if (!exists && annotatingAttachment === att) {
            annotatingAttachment = null
            vm.toast.value = "图片文件不存在，无法标注"
        }
    }
    annotatingAttachment?.let { att ->
        val srcFile = att.file
        if (srcFile != null) {
            ImageAnnotateDialog(
                sourceFile = srcFile,
                onSaveAnnotated = { annotatedFile ->
                    scope.launch {
                        val newRel = withContext(Dispatchers.IO) {
                            runCatching {
                                annotatedFile.canonicalFile.relativeTo(wsRoot.canonicalFile).invariantSeparatorsPath
                            }.getOrElse { annotatedFile.name }
                        }
                        val replaced = ChatAttachment(
                            label = annotatedFile.name,
                            relPath = newRel,
                            file = annotatedFile,
                            isImage = true,
                        )
                        attachments = attachments.map { if (it.relPath == att.relPath) replaced else it }
                        Haptics.confirm(view)
                        vm.toast.value = "已完成图片标注：${annotatedFile.name}"
                        annotatingAttachment = null
                    }
                },
                onDismiss = { annotatingAttachment = null },
            )
        }
    }

    // ============ A5 文件变更回滚历史 & Diff 弹窗 ============
    if (showCheckpointSheet) {
        CheckpointHistorySheet(
            checkpoints = checkpoints,
            onInspect = { cp ->
                scope.launch {
                    val (beforeText, afterText) = withContext(Dispatchers.IO) {
                        val before = vm.checkpointRepo.readBeforeContent(cp.id).orEmpty()
                        val curFile = vm.workspaceRepo.resolve(cp.relPath)
                        val after = if (curFile.isFile) runCatching { curFile.readText() }.getOrDefault("") else ""
                        before to after
                    }
                    inspectingCheckpoint = Triple(cp, beforeText, afterText)
                }
            },
            onClearAll = {
                vm.clearCheckpoints()
                Haptics.tick(view)
            },
            onDismiss = { showCheckpointSheet = false },
        )
    }

    inspectingCheckpoint?.let { (cp, beforeText, afterText) ->
        CheckpointDiffDialog(
            checkpoint = cp,
            beforeText = beforeText,
            afterText = afterText,
            onRollback = {
                vm.rollbackCheckpoint(cp.id)
                Haptics.confirm(view)
                inspectingCheckpoint = null
                showCheckpointSheet = false
            },
            onDismiss = { inspectingCheckpoint = null },
        )
    }

    // ============ A3 离线 Mermaid / SVG 图表预览弹窗 ============
    previewDiagram?.let { (kind, source) ->
        DiagramPreviewDialog(
            kind = kind,
            source = source,
            darkTheme = isDarkSurface,
            onSaveSvgOrHtml = { fileName, content ->
                scope.launch {
                    val res = withContext(Dispatchers.IO) { vm.workspaceRepo.writeTextFile(fileName, content) }
                    if (res.isSuccess) {
                        Haptics.confirm(view)
                        vm.toast.value = "已保存到工作区：$fileName"
                    } else {
                        vm.toast.value = "保存失败：${res.exceptionOrNull()?.message}"
                    }
                }
            },
            onDismiss = { previewDiagram = null },
        )
    }

    // ============ A3 交互式沙箱代码运行抽屉 ============
    runCodeTarget?.let { (lang, code) ->
        CodeRunResultSheet(
            language = lang,
            code = code,
            onSaveOutputToWorkspace = { suggestedName, outputText ->
                scope.launch {
                    val res = withContext(Dispatchers.IO) { vm.workspaceRepo.writeTextFile(suggestedName, outputText) }
                    if (res.isSuccess) {
                        Haptics.confirm(view)
                        vm.toast.value = "输出已保存：$suggestedName"
                    } else {
                        vm.toast.value = "保存输出失败：${res.exceptionOrNull()?.message}"
                    }
                }
            },
            onDismiss = { runCodeTarget = null },
        )
    }

    // ============ 提示词模板弹层（接入 W6-5 交互式 {{变量}} 填写引擎） ============
    if (showTemplates) {
        PromptTemplatesSheet(
            userTemplates = settings.promptTemplates,
            onInsert = { tpl ->
                Haptics.tick(view)
                showTemplates = false
                triggerTemplateOrRecipe(
                    title = tpl.title,
                    template = tpl.content,
                    launchArena = false,
                )
            },
            onSaveUserTemplates = { updated -> vm.savePromptTemplates(updated) },
            onDismiss = { showTemplates = false },
        )
    }

    // ============ W6-5 交互式 {{变量}} 提示词填写弹窗 ============
    pendingPromptFill?.let { (fillTitle, fillTemplate, fillLaunchArena) ->
        val macros = remember(curModelId, wsRoot.absolutePath) { buildPromptMacros() }
        PromptVariableFillDialog(
            title = fillTitle,
            template = fillTemplate,
            macros = macros,
            confirmSendLabel = if (fillLaunchArena) "双模型对比" else "直接发送",
            onInsert = { rendered ->
                pendingPromptFill = null
                Haptics.tick(view)
                handleRenderedPrompt(rendered, launchArena = false, autoSend = false)
            },
            onSend = { rendered ->
                if (fillLaunchArena) {
                    pendingPromptFill = null
                    Haptics.tick(view)
                    handleRenderedPrompt(rendered, launchArena = true, autoSend = true)
                } else if (isBusy) {
                    Haptics.reject(view)
                    vm.toast.value = "当前正在生成中，请先停止后再发送"
                } else if (!SlashCommands.hasAvailableProvider(settings, session)) {
                    Haptics.reject(view)
                    input = if (input.isBlank()) rendered else "$input\n$rendered"
                    vm.toast.value = "未配置可用 API 提供商或模型，已将填充内容保留到输入框"
                    pendingPromptFill = null
                } else {
                    Haptics.tick(view)
                    val sent = submitCurrentDraft(
                        overrideText = rendered,
                        overrideAttachments = emptyList(),
                        clearComposer = false,
                    )
                    if (sent) {
                        autoFollow = true
                        pendingPromptFill = null
                    }
                }
            },
            onDismiss = { pendingPromptFill = null },
        )
    }

    // ============ W6-4 固定工作区文件选择器（单层弹层切换，关闭后自动回到上下文检查器） ============
    if (showPinnedFilesPicker) {
        PinnedFilesPickerSheet(
            workspaceRoot = wsRoot,
            pinnedRelPaths = session?.pinnedWorkspaceFiles.orEmpty(),
            onTogglePin = { rel ->
                Haptics.tick(view)
                vm.togglePinWorkspaceFile(rel)
            },
            onDismiss = {
                showPinnedFilesPicker = false
                if (reopenInspectorAfterPinnedPicker) {
                    reopenInspectorAfterPinnedPicker = false
                    showContextInspector = true
                }
            },
        )
    }

    // ============ W6-3 / W30 精美离线导出与打印（支持整会话 / 单条 / 多选过滤会话） ============
    if (showExportSheet) {
        val curSess = exportCustomSession ?: session
        if (curSess != null) {
            ChatExportSheet(
                session = curSess,
                singleMessage = exportSingleMsg,
                onDismiss = {
                    showExportSheet = false
                    exportSingleMsg = null
                    exportCustomSession = null
                },
                onMessage = { vm.toast.value = it },
            )
        } else {
            showExportSheet = false
            exportSingleMsg = null
            exportCustomSession = null
        }
    }

    // ============ W30 多选批量删除确认弹窗 ============
    if (showBatchDeleteConfirm) {
        val count = selectedTurnCount
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { ClaudeDialogTitle("删除选中的 $count 条对话？") },
            text = {
                Text(
                    "删除后将从当前会话永久移除所选消息及关联工具记录，此操作不可撤销。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val sid = session?.id
                        val idsToDelete = selectedMsgIds
                        val deletedTurnCount = selectedTurnCount
                        if (sid != null && idsToDelete.isNotEmpty()) {
                            val spokenId = speakingMsgId
                            if (spokenId != null && spokenId in idsToDelete) {
                                ttsSpeaker.stop()
                            }
                            Haptics.reject(view)
                            vm.deleteMessagesBatch(sid, idsToDelete)
                            vm.toast.value = "已删除 $deletedTurnCount 条对话"
                        }
                        exitSelectionMode()
                    },
                ) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) {
                    Text("取消")
                }
            },
        )
    }

    // ============ W6-2 全局跨库 Spotlight 搜索弹窗 ============
    if (showUniversalSearch) {
        val searchMemories by produceState<List<MemoryEntry>>(
            initialValue = emptyList(),
            showUniversalSearch,
        ) {
            value = withContext(Dispatchers.IO) {
                runCatching { MemoryRepo(context).list() }.getOrDefault(emptyList())
            }
        }
        UniversalSearchDialog(
            sessions = mergedDrawerSessions,
            memories = searchMemories,
            workspaceRoot = wsRoot,
            projects = settings.projects,
            bookmarkedMsgIds = bookmarkedMsgIds,
            onJumpMessage = { sid, mid ->
                showUniversalSearch = false
                if (mid != null) {
                    vm.pendingScrollTarget.value = sid to mid
                }
                if (session?.id != sid) {
                    vm.openSession(sid)
                }
            },
            onJumpMemory = { key ->
                showUniversalSearch = false
                vm.pendingMemoryKey.value = key
                vm.settingsPageRequest.value = "memory"
                vm.navRequest.value = "settings"
            },
            onOpenFile = { relPath, isDir ->
                showUniversalSearch = false
                if (isDir) {
                    vm.navRequest.value = "workspace"
                } else {
                    scope.launch {
                        val resolved = withContext(Dispatchers.IO) {
                            runCatching { vm.workspaceRepo.resolve(relPath) }
                                .getOrNull()
                                ?.takeIf { it.exists() && it.isFile }
                        }
                        if (resolved != null) {
                            previewFile = resolved
                        } else {
                            vm.toast.value = "文件不存在：$relPath"
                        }
                    }
                }
            },
            onDismiss = { showUniversalSearch = false },
        )
    }

    // ============ W6-1 双模型同屏对比选择器 ============
    if (showArenaPicker) {
        ArenaModelPickerSheet(
            slots = availableArenaSlots,
            currentProviderId = activeProvider?.id,
            currentModelId = curModelId,
            initialPrompt = arenaPrefillPrompt,
            isBusy = isRunning || arenaState?.isRunning == true,
            onStart = { promptText, slotA, slotB ->
                Haptics.confirm(view)
                showArenaPicker = false
                autoFollow = true
                if (input.trim() == promptText.trim()) {
                    input = ""
                }
                vm.startArenaCompare(promptText.trim(), slotA, slotB)
            },
            onDismiss = { showArenaPicker = false },
        )
    }

    // ============ W8-2 智能体预设抽屉 ============
    if (showAssistantPresets) {
        val globalToolCount = settings.enabledTools.size + settings.customTools.count { it.enabled }
        AssistantPresetSheet(
            presets = assistantPresets,
            currentToolCount = globalToolCount,
            onLaunchPreset = { preset ->
                Haptics.confirm(view)
                showAssistantPresets = false
                vm.startWithAssistantPreset(preset)
            },
            onSaveCustomPreset = { preset ->
                Haptics.confirm(view)
                vm.saveCustomAssistantPreset(preset)
            },
            onDuplicatePreset = { preset ->
                Haptics.tick(view)
                vm.duplicateAssistantPreset(preset)
            },
            onDeleteCustomPreset = { id ->
                Haptics.reject(view)
                vm.deleteCustomAssistantPreset(id)
            },
            onDismiss = { showAssistantPresets = false },
        )
    }

    // ============ W12-1 多步工作流宏抽屉 ============
    if (showWorkflowSheet) {
        WorkflowMacrosSheet(
            macros = workflowMacros,
            isBusy = isBusy,
            onRunMacro = { macro, vals ->
                showWorkflowSheet = false
                vm.runWorkflowMacro(macro, vals)
            },
            onSaveCustom = { vm.saveCustomWorkflowMacro(it) },
            onDuplicate = { vm.duplicateWorkflowMacro(it) },
            onDeleteCustom = { vm.deleteCustomWorkflowMacro(it) },
            onDismiss = { showWorkflowSheet = false },
        )
    }

    // ============ W21 Claude Projects（项目空间中心：指令 / 知识库文件 / 工具方案 / 项目会话） ============
    if (showProjectHub) {
        val projectWorkspaceFiles by produceState<List<String>>(
            initialValue = emptyList(),
            showProjectHub,
            settings.workspaceDir,
            wsRoot.absolutePath,
        ) {
            value = withContext(Dispatchers.IO) {
                listWorkspaceFilesRecursive(wsRoot, maxDepth = 4, maxFiles = 200).map { it.relativePath }
            }
        }
        ProjectHubSheet(
            initialProject = projectHubTarget,
            projects = settings.projects,
            sessions = sessions,
            workspaceFiles = projectWorkspaceFiles,
            onDismiss = {
                showProjectHub = false
                projectHubTarget = null
                projectHubStartInCreate = false
            },
            onSelectSession = { sid ->
                showProjectHub = false
                projectHubTarget = null
                projectHubStartInCreate = false
                vm.openSession(sid)
            },
            onCreateSessionInProject = { pid ->
                showProjectHub = false
                projectHubTarget = null
                projectHubStartInCreate = false
                vm.createSessionInProject(pid)
            },
            onSaveProject = { proj ->
                vm.saveProject(proj)
            },
            onDeleteProject = { pid ->
                vm.deleteProject(pid)
                if (projectHubTarget?.id == pid) {
                    projectHubTarget = null
                }
            },
            startInCreateMode = projectHubStartInCreate,
        )
    }

    // ============ W12-2 回复历史版本 / 双模型行级差异对比 ============
    replyDiffTarget?.let { target ->
        ReplyDiffDialog(
            title = target.title,
            leftLabel = target.leftLabel,
            leftText = target.leftText,
            rightLabel = target.rightLabel,
            rightText = target.rightText,
            versionChoices = target.versionChoices,
            initialLeftIndex = target.initialLeftIndex,
            initialRightIndex = target.initialRightIndex,
            onDismiss = { replyDiffTarget = null },
        )
    }

    // ============ W10-2 离线工作区知识库弹层 ============
    if (showKnowledgeBase) {
        KnowledgeBaseSheet(
            stats = ragStats,
            ragEnabled = session?.workspaceRagEnabled == true,
            indexing = ragIndexing,
            onToggleRag = { enabled ->
                Haptics.tick(view)
                vm.setSessionWorkspaceRagEnabled(enabled)
            },
            onRebuildIndex = {
                Haptics.tick(view)
                vm.rebuildWorkspaceRagIndex(true)
            },
            onTestSearch = { q -> vm.searchWorkspaceRag(q, 6) },
            onOpenFile = { path ->
                showKnowledgeBase = false
                scope.launch {
                    val resolved = withContext(Dispatchers.IO) {
                        runCatching { vm.workspaceRepo.resolve(path) }
                            .getOrNull()
                            ?.takeIf { it.exists() && it.isFile }
                    }
                    if (resolved != null) {
                        previewFile = resolved
                    } else {
                        vm.toast.value = "文件不存在：$path"
                    }
                }
            },
            onDismiss = { showKnowledgeBase = false },
        )
    }

    // ============ W15 跨会话消息收藏夹抽屉 ============
    if (showBookmarksSheet) {
        BookmarksSheet(
            bookmarks = bookmarks,
            onJumpToMessage = { sid, mid ->
                showBookmarksSheet = false
                vm.openBookmarkedMessage(sid, mid)
            },
            onUpdateMeta = { id, note, tags ->
                vm.updateBookmarkMeta(id, note, tags)
            },
            onRemove = { id ->
                vm.removeBookmark(id)
            },
            onDismiss = { showBookmarksSheet = false },
        )
    }

    // ============ W15 全屏代码阅读器弹窗 ============
    fullscreenCodeTarget?.let { (code, rawLang) ->
        val normLang = rawLang.trim().lowercase(Locale.ROOT)
        val diagramKind = DiagramPreviewRenderer.normalizeDiagramKind(rawLang, code)
        val isRenderable = normLang == "html" || normLang == "htm" ||
            diagramKind == "svg" || diagramKind == "mermaid" ||
            normLang == "svg" || normLang == "mermaid"
        CodeFullscreenDialog(
            code = code,
            language = rawLang,
            onSaveToWorkspace = { fileName, body ->
                vm.saveCodeSnippetToWorkspaceSuspend(fileName, body)
            },
            onOpenArtifactStudio = if (isRenderable) {
                {
                    fullscreenCodeTarget = null
                    openArtifactStudioForBlock(code, rawLang)
                }
            } else {
                null
            },
            onDismiss = { fullscreenCodeTarget = null },
        )
    }

    // ============ W20 交互式全屏表格阅读器（列排序 / 实时过滤 / CSV·TSV 导出到工作区） ============
    fullscreenTableTarget?.let { (headers, rows) ->
        TableFullscreenDialog(
            headers = headers,
            rows = rows,
            onDismiss = { fullscreenTableTarget = null },
            onSaveCsv = { name, csv -> vm.saveWorkspaceTextFile(name, csv) },
        )
    }

    // ============ W10-4 / W15 统一成品工作台（HTML / SVG / Mermaid / Markdown / Code） ============
    val studioArtifacts = adHocArtifactList ?: sessionArtifacts
    if (showArtifactStudio && studioArtifacts.isNotEmpty()) {
        ArtifactStudioDialog(
            artifacts = studioArtifacts,
            initialArtifactId = selectedArtifactId,
            isDark = isDarkSurface,
            onSaveToWorkspace = { art, name -> vm.saveArtifactToWorkspace(art, name) },
            onIteratePrompt = { art ->
                showArtifactStudio = false
                adHocArtifactList = null
                val prefix = "请基于「${art.title}」(v${art.versionNumber}) 继续优化："
                input = if (input.isBlank()) prefix else "$prefix\n$input"
                Haptics.tick(view)
            },
            onToast = { vm.toast.value = it },
            onDismiss = {
                showArtifactStudio = false
                adHocArtifactList = null
            },
        )
    }

    // ============ 会话设置弹层（toolProfile 与推理覆盖统一为本地草稿，点击「保存设置」才提交） ============
    if (showSessionSettings) {
        val globalToolCount = settings.enabledTools.size + settings.customTools.count { it.enabled }
        SessionSettingsSheet(
            session = session,
            globalEnabledTools = settings.enabledTools,
            externalToolCount = settings.customTools.count { it.enabled },
            globalToolCount = globalToolCount,
            onSave = { temp, topP, maxTokens, sysPrompt, clearSys, toolProfile, reasoningOverride, thinkingBudget ->
                vm.updateSessionParams(
                    temperature = temp,
                    topP = topP,
                    maxTokens = maxTokens,
                    systemPrompt = sysPrompt,
                    clearSystemPrompt = clearSys,
                )
                if (toolProfile != session?.toolProfile.orEmpty()) {
                    vm.setSessionToolProfile(toolProfile)
                }
                if (reasoningOverride != session?.reasoningEffortOverride) {
                    vm.setSessionReasoningEffort(reasoningOverride)
                }
                if (thinkingBudget != session?.thinkingBudgetOverride) {
                    vm.setSessionThinkingBudget(thinkingBudget)
                }
                Haptics.confirm(view)
                vm.toast.value = "会话参数已保存"
                showSessionSettings = false
            },
            onInsertBoundary = {
                vm.insertContextBoundary()
                showSessionSettings = false
            },
            onClearBoundary = {
                vm.clearContextBoundary()
                showSessionSettings = false
            },
            onDismiss = { showSessionSettings = false },
        )
    }

    // ============ 角色卡 BottomSheet ============
    if (showCharacters) {
        CharacterSheet(
            vm = vm,
            onPicked = { c ->
                vm.startWithCharacter(c)
                showCharacters = false
                scope.launch { drawerState.close() }
            },
            onDismiss = { showCharacters = false },
        )
    }

    // ============ 模型选择 / 换模型重新生成 BottomSheet ============
    if (showModelPicker) {
        val regenTarget = regenModelTargetMsgId
        var query by remember(showModelPicker) { mutableStateOf("") }
        val focusMgr = LocalFocusManager.current
        LaunchedEffect(showModelPicker) {
            if (showModelPicker) runCatching { focusMgr.clearFocus(force = true) }
        }
        ModalBottomSheet(
            onDismissRequest = {
                showModelPicker = false
                regenModelTargetMsgId = null
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = claudeSheetContainerColor(),
            tonalElevation = 0.dp,
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    if (regenTarget != null) "换模型重新生成" else "选择模型",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = LocalEditorialFontFamily.current,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                ClaudeSearchPill(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "搜索模型…",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                )
                val activeProviders = settings.providers.filter { p ->
                    p.enabled && p.enabledModels.isNotEmpty()
                }
                if (activeProviders.isEmpty()) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                    ) {
                        Text(
                            "暂无可用模型，请先配置 API 提供商并启用模型",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = {
                                showModelPicker = false
                                regenModelTargetMsgId = null
                                vm.navRequest.value = "providers"
                            },
                        ) {
                            Text("去配置提供商")
                        }
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f, fill = false),
                        contentPadding = PaddingValues(top = 2.dp, bottom = 24.dp),
                    ) {
                        activeProviders.forEach { p ->
                            val filtered = p.enabledModels.filter { it.contains(query, ignoreCase = true) }
                            if (filtered.isNotEmpty()) {
                                item(key = "hdr-${p.id}") {
                                    Text(
                                        p.name.ifBlank { p.id },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 4.dp),
                                    )
                                }
                                items(filtered.size, key = { "${p.id}-${filtered[it]}-$it" }) { i ->
                                    val m = filtered[i]
                                    val selected = regenTarget == null && session?.modelId == m && session?.providerId == p.id
                                    val meta = ModelRegistry.lookup(m)

                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 2.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(
                                                if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                                else Color.Transparent,
                                            ),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    Haptics.tick(view)
                                                    if (regenTarget != null) {
                                                        val targetMsg = messages.firstOrNull { it.id == regenTarget }
                                                        if (targetMsg?.role == "user") {
                                                            vm.updateSessionModel(p.id, m)
                                                            vm.resendFrom(regenTarget)
                                                        } else {
                                                            vm.regenerateWithModel(regenTarget, p.id, m)
                                                        }
                                                    } else {
                                                        vm.updateSessionModel(p.id, m)
                                                    }
                                                    showModelPicker = false
                                                    regenModelTargetMsgId = null
                                                }
                                                .padding(horizontal = 12.dp, vertical = 9.dp),
                                        ) {
                                            Box(
                                                Modifier
                                                    .width(3.dp)
                                                    .height(30.dp)
                                                    .background(
                                                        if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                                        RoundedCornerShape(2.dp),
                                                    ),
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            ModelLogo(m, 28.dp)
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    m,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontFamily = Mono,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                val isDarkSheet = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                                                val badges = buildList {
                                                    when (ModelRegistry.kindOf(m)) {
                                                        ModelKind.IMAGE -> add("生图" to if (isDarkSheet) 0xFFFCA5A5 else 0xFFC5221F)
                                                        ModelKind.VIDEO -> add("视频" to if (isDarkSheet) 0xFFFCA5A5 else 0xFFC5221F)
                                                        else -> {}
                                                    }
                                                    meta.tools?.let { if (it) add("工具调用" to if (isDarkSheet) 0xFF93C5FD else 0xFF1557B0) }
                                                    if (meta.vision) add("视觉" to if (isDarkSheet) 0xFFD8B4FE else 0xFF7B1FA2)
                                                    if (meta.reasoning) add("深度思考" to if (isDarkSheet) 0xFFFDBA74 else 0xFFC2410C)
                                                    meta.contextLength?.let { add("ctx ${it / 1000}k" to if (isDarkSheet) 0xFFC2C0B6 else 0xFF6E6B64) }
                                                    if (meta === ModelMeta.UNKNOWN) add("自定义" to if (isDarkSheet) 0xFFC2C0B6 else 0xFF6E6B64)
                                                }
                                                if (badges.isNotEmpty()) {
                                                    FlowRow(
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                                    ) {
                                                        badges.forEach { (t, c) ->
                                                            Box(
                                                                Modifier
                                                                    .background(
                                                                        Color(c).copy(alpha = if (isDarkSheet) 0.18f else 0.12f),
                                                                        RoundedCornerShape(4.dp),
                                                                    )
                                                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                                            ) {
                                                                Text(
                                                                    t,
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = Color(c),
                                                                    maxLines = 1,
                                                                    softWrap = false,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            if (selected) {
                                                Icon(Icons.Filled.CheckCircle, "已选", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                            }
                                        }

                                        if (selected) {
                                            val modelMax = meta.contextLength ?: Int.MAX_VALUE
                                            val defaultLabel = meta.contextLength?.let { "默认(${it / 1024}k)" } ?: "默认"
                                            val curCtx = session?.contextOverride ?: 0
                                            val options = listOf(0, 131072, 262144, 524288, 1048576, 2097152)
                                            val labels = mapOf(
                                                0 to defaultLabel,
                                                131072 to "128k",
                                                262144 to "256k",
                                                524288 to "512k",
                                                1048576 to "1M",
                                                2097152 to "2M",
                                            )
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(start = 16.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
                                            ) {
                                                Text(
                                                    "上下文",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(top = 5.dp, end = 2.dp),
                                                )
                                                options.forEach { opt ->
                                                    val support = opt == 0 || opt <= modelMax
                                                    ClaudeFilterChip(
                                                        selected = curCtx == opt,
                                                        onClick = { if (support) vm.setSessionContext(opt) },
                                                        label = labels[opt] ?: "默认",
                                                        enabled = support,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ============ 消息长按 / 「⋯ 更多」完整操作弹层（支持多轮 AssistantTurn 原子组操作） ============
    selectedMsg?.let { sm ->
        val activeTurn = selectedTurn
        val hasText = sm.content.isNotBlank()
        val msgActionSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        fun closeMsgSheet() {
            selectedMsg = null
            selectedTurn = null
        }
        fun dismissMsgSheetThen(action: () -> Unit) {
            scope.launch {
                try {
                    msgActionSheetState.hide()
                } finally {
                    closeMsgSheet()
                }
                action()
            }
        }
        ModalBottomSheet(
            onDismissRequest = { closeMsgSheet() },
            sheetState = msgActionSheetState,
            containerColor = claudeSheetContainerColor(),
            tonalElevation = 0.dp,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
            ) {
                Text(
                    if (sm.role == "user") "你的消息" else "AI 消息",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = LocalEditorialFontFamily.current,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    sm.content.take(140).ifBlank { if (sm.toolCalls.isNotEmpty() || (activeTurn?.totalToolCount ?: 0) > 0) "（工具执行轮次）" else "（无文本内容）" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (hasText) {
                    SheetActionItem(Icons.Filled.ContentCopy, "复制全文") {
                        clipboard.setText(AnnotatedString(sm.content))
                        Haptics.tick(view)
                        vm.toast.value = "已复制 · ${sm.content.length} 字"
                        closeMsgSheet()
                    }
                    SheetActionItem(Icons.Filled.FormatQuote, "引用回复") {
                        quoteMessageIntoComposer(sm.content)
                        closeMsgSheet()
                    }
                    SheetActionItem(Icons.Filled.SelectAll, "自由选词复制") {
                        dismissMsgSheetThen { selectTextContent = sm.content }
                    }
                    SheetActionItem(Icons.Filled.Psychology, "提取为记忆") {
                        val turnIds = activeTurn?.allMessageIds?.toSet() ?: setOf(sm.id)
                        val msgIdx = messages.indexOfFirst { it.id in turnIds }
                        val prevUser = if (sm.role != "user" && msgIdx > 0) {
                            messages.subList(0, msgIdx).lastOrNull { it.role == "user" && it.content.isNotBlank() }
                        } else null
                        val turnMsgs = buildList {
                            if (prevUser != null) add(prevUser)
                            addAll(messages.filter { it.id in turnIds && it.content.isNotBlank() })
                            if (none { it.id == sm.id }) add(sm)
                        }
                        dismissMsgSheetThen { launchMemoryExtraction(turnMsgs) }
                    }
                }
                SheetActionItem(Icons.Filled.Checklist, "多选消息", enabled = !isBusy) {
                    Haptics.tick(view)
                    val initialIds = activeTurn?.allMessageIds?.toSet() ?: setOf(sm.id)
                    selectedMsgIds = initialIds
                    selectionMode = true
                    closeMsgSheet()
                }
                if (sm.role == "user") {
                    SheetActionItem(Icons.Filled.Edit, "编辑并重发 / 仅修改文字", enabled = !isBusy) {
                        dismissMsgSheetThen { editingMsg = sm }
                    }
                    SheetActionItem(Icons.Filled.Replay, "重新发送", enabled = !isBusy) {
                        vm.resendFrom(sm.id)
                        closeMsgSheet()
                    }
                } else {
                    SheetActionItem(Icons.Filled.Replay, "重新生成", enabled = !isBusy) {
                        vm.regenerateFrom(sm.id)
                        closeMsgSheet()
                    }
                    SheetActionItem(Icons.Filled.SwapHoriz, "换模型重新生成", enabled = !isBusy) {
                        dismissMsgSheetThen {
                            regenModelTargetMsgId = sm.id
                            showModelPicker = true
                        }
                    }
                    if (MessageVersionHelper.versionCount(sm) > 1) {
                        SheetActionItem(Icons.AutoMirrored.Filled.CompareArrows, "对比历史版本") {
                            dismissMsgSheetThen { openVersionDiffFor(sm) }
                        }
                    }
                    if (hasText) {
                        SheetActionItem(
                            icon = if (speakingMsgId == sm.id) Icons.Filled.StopCircle else Icons.AutoMirrored.Filled.VolumeUp,
                            label = if (speakingMsgId == sm.id) "停止朗读" else "语音朗读",
                        ) {
                            val wasSpeaking = speakingMsgId == sm.id
                            if (!wasSpeaking && TtsSpeaker.stripForSpeech(sm.content).isBlank()) {
                                vm.toast.value = "该消息无可朗读正文"
                            } else {
                                ttsSpeaker.toggle(sm.id, sm.content)
                            }
                            closeMsgSheet()
                        }
                        session?.let { curSess ->
                            val isStarred = sm.id in bookmarkedMsgIds
                            SheetActionItem(
                                icon = if (isStarred) Icons.Filled.Star else Icons.Filled.StarBorder,
                                label = if (isStarred) "取消收藏" else "收藏消息",
                            ) {
                                Haptics.tick(view)
                                vm.toggleBookmark(curSess, sm)
                                closeMsgSheet()
                            }
                        }
                        SheetActionItem(Icons.Filled.Share, "分享精美卡片") {
                            dismissMsgSheetThen {
                                exportSingleMsg = sm
                                showExportSheet = true
                            }
                        }
                    }
                }
                SheetActionItem(
                    icon = Icons.Filled.PushPin,
                    label = if (sm.pinnedInContext) "取消钉选上下文" else "钉选上下文（压缩保留）",
                    enabled = !isBusy,
                ) {
                    Haptics.tick(view)
                    if (activeTurn != null) {
                        vm.togglePinMessageGroup(activeTurn.allMessageIds, !sm.pinnedInContext)
                    } else {
                        vm.togglePinMessageInContext(sm.id)
                    }
                    closeMsgSheet()
                }
                SheetActionItem(
                    icon = Icons.Filled.Block,
                    label = if (sm.excludedFromContext) "恢复纳入上下文" else "排除出上下文（不发给模型）",
                    enabled = !isBusy,
                ) {
                    Haptics.tick(view)
                    if (activeTurn != null) {
                        vm.toggleExcludeMessageGroup(activeTurn.allMessageIds, !sm.excludedFromContext)
                    } else {
                        vm.toggleExcludeMessageFromContext(sm.id)
                    }
                    closeMsgSheet()
                }
                SheetActionItem(
                    icon = Icons.Filled.History,
                    label = if (session?.contextBoundaryMsgId != null) "恢复完整上下文" else "开启新上下文（保留历史）",
                    enabled = !isBusy,
                ) {
                    Haptics.tick(view)
                    if (session?.contextBoundaryMsgId != null) {
                        vm.clearContextBoundary()
                    } else {
                        vm.insertContextBoundary()
                    }
                    closeMsgSheet()
                }
                SheetActionItem(Icons.Filled.AccountTree, "从此消息创建分支") {
                    vm.forkSessionFrom(sm.id)
                    closeMsgSheet()
                }
                SheetActionItem(Icons.AutoMirrored.Filled.Undo, "回退到此消息之前", enabled = !isBusy) {
                    vm.rewindTo(activeTurn?.leadMessageId ?: sm.id)
                    closeMsgSheet()
                }
                SheetActionItem(
                    icon = Icons.Filled.Delete,
                    label = if (isBusy) "删除消息（请先停止生成）" else "删除消息",
                    enabled = !isBusy,
                    tint = MaterialTheme.colorScheme.error,
                ) {
                    val spokenId = speakingMsgId
                    if (spokenId != null && (spokenId == sm.id || (activeTurn != null && spokenId in activeTurn.allMessageIds))) {
                        ttsSpeaker.stop()
                    }
                    Haptics.reject(view)
                    if (activeTurn != null) {
                        vm.deleteMessageGroup(activeTurn.allMessageIds)
                    } else {
                        vm.deleteMessage(sm.id)
                    }
                    closeMsgSheet()
                }
            }
        }
    }

    // ============ 编辑用户消息对话框 ============
    editingMsg?.let { target ->
        var draft by remember(target.id) { mutableStateOf(target.content) }
        AlertDialog(
            onDismissRequest = { editingMsg = null },
            title = { Text("编辑消息") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    minLines = 3,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        enabled = draft.isNotBlank() && !isBusy,
                        onClick = {
                            vm.editMessageOnly(target.id, draft.trim())
                            Haptics.confirm(view)
                            vm.toast.value = "已更新消息内容"
                            editingMsg = null
                        },
                    ) { Text("仅保存") }
                    Button(
                        enabled = draft.isNotBlank() && !isBusy,
                        onClick = {
                            Haptics.tick(view)
                            vm.editAndResend(target.id, draft.trim())
                            editingMsg = null
                        },
                    ) { Text("保存并重发") }
                }
            },
            dismissButton = {
                TextButton(onClick = { editingMsg = null }) { Text("取消") }
            },
        )
    }

    // ============ W32 全屏 Claude 自由选词与按段点选阅读器 ============
    selectTextContent?.let { fullText ->
        SelectTextSheet(
            text = fullText,
            onQuoteReply = { snippet ->
                quoteMessageIntoComposer(snippet)
                selectTextContent = null
            },
            onSaveMemory = { key, content ->
                vm.saveQuickMemoryNote(key, content) { ok ->
                    if (ok) {
                        Haptics.confirm(view)
                        vm.toast.value = "已存入长期记忆：$key"
                    } else {
                        Haptics.reject(view)
                        vm.toast.value = "保存长期记忆失败"
                    }
                }
                selectTextContent = null
            },
            onToast = { vm.toast.value = it },
            onDismiss = { selectTextContent = null },
        )
    }

    // ============ W32 AI 长期记忆一键提炼审阅抽屉 ============
    if (showMemoryExtractSheet) {
        MemoryExtractSheet(
            isExtracting = isExtractingMemory,
            candidates = memoryExtractCandidates,
            errorMessage = memoryExtractError,
            isSaving = isSavingMemories,
            onCancel = {
                vm.cancelExtractMemories()
                showMemoryExtractSheet = false
            },
            onRetry = {
                if (memoryExtractSourceMsgs.isNotEmpty()) {
                    launchMemoryExtraction(memoryExtractSourceMsgs)
                }
            },
            onSaveSelected = { chosen ->
                if (!isSavingMemories && chosen.isNotEmpty()) {
                    isSavingMemories = true
                    vm.saveMemoryCandidates(chosen) { savedCount ->
                        isSavingMemories = false
                        showMemoryExtractSheet = false
                        if (savedCount > 0) {
                            Haptics.confirm(view)
                            vm.toast.value = "已保存 $savedCount 条长期记忆"
                        } else {
                            vm.toast.value = "未保存新的长期记忆"
                        }
                    }
                }
            },
            onDismiss = {
                vm.cancelExtractMemories()
                showMemoryExtractSheet = false
            },
        )
    }

    // ============ 重命名会话对话框 ============
    renamingSession?.let { target ->
        var newTitle by remember(target.id) { mutableStateOf(target.title) }
        AlertDialog(
            onDismissRequest = { renamingSession = null },
            title = { Text("重命名会话") },
            text = {
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    singleLine = true,
                    placeholder = { Text("输入新标题") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newTitle.isNotBlank(),
                    onClick = {
                        vm.renameSession(target.id, newTitle.trim())
                        Haptics.confirm(view)
                        vm.toast.value = "会话已重命名"
                        renamingSession = null
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renamingSession = null }) { Text("取消") }
            },
        )
    }

    // ============ 删除会话确认对话框 ============
    deletingSession?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingSession = null },
            title = { Text("删除会话") },
            text = { Text("确认删除「${target.title.ifBlank { "新会话" }}」？删除后可在提示栏内一键撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        val snapshot = target
                        Haptics.reject(view)
                        vm.deleteSession(snapshot.id)
                        deletedSessionsForUndo = listOf(snapshot)
                        deletingSession = null
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletingSession = null }) { Text("取消") }
            },
        )
    }

    // ============ HTML 离线预览弹层 ============
    previewHtml?.let { html ->
        HtmlPreviewDialog(
            html = html,
            onDismiss = { previewHtml = null },
        )
    }

    // ============ 工作区文件预览 ============
    previewFile?.let { file ->
        val relPath by produceState(initialValue = file.name, file.absolutePath, wsRoot.absolutePath) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    file.canonicalFile.relativeTo(wsRoot.canonicalFile).invariantSeparatorsPath
                }.getOrElse { file.name }
            }
        }
        FilePreviewDialog(
            file = file,
            workspaceRoot = wsRoot,
            relativePath = relPath,
            codeTheme = settings.theme.codeTheme,
            onCopyRef = {
                clipboard.setText(AnnotatedString("@$relPath"))
                Haptics.tick(view)
                vm.toast.value = "已复制引用"
            },
            onSendDraftToChat = { payload ->
                ChatDraftBridge.enqueue(payload)
                previewFile = null
            },
            onDelete = null,
            onClose = { previewFile = null },
        )
    }

    // ============ 崩溃报告提示 ============
    crashReport?.let { report ->
        AlertDialog(
            onDismissRequest = { crashReport = null },
            title = { Text("检测到上次异常退出") },
            text = {
                Column {
                    Text(
                        "检测到上次运行异常退出，可复制下方堆栈并在「设置 → 关于 → 问题反馈」中提交（已自动保存）：",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        report.take(1500),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = Mono,
                        maxLines = 10,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(report))
                        crashReport = null
                    },
                ) { Text("复制堆栈") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        CrashHandler.clear(context)
                        crashReport = null
                    },
                ) { Text("清除并忽略") }
            },
        )
    }
}

@Composable
private fun ContextBoundaryDivider(onRestore: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
            Text(
                " 新上下文起点（上方历史不发送给模型） ",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
        }
        TextButton(
            onClick = onRestore,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        ) {
            Icon(Icons.Filled.RestartAlt, null, Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text("恢复完整上下文", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SheetActionItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val effectiveTint = if (enabled) tint else tint.copy(alpha = 0.38f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = effectiveTint)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = effectiveTint)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PromptTemplatesSheet(
    userTemplates: List<PromptTemplate>,
    onInsert: (PromptTemplate) -> Unit,
    onSaveUserTemplates: (List<PromptTemplate>) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("全部") }
    var editingTemplate by remember { mutableStateOf<PromptTemplate?>(null) }
    var isCreating by remember { mutableStateOf(false) }

    val allTemplates = remember(userTemplates) { userTemplates + BUILTIN_PROMPT_TEMPLATES }
    val userIds = remember(userTemplates) { userTemplates.map { it.id }.toSet() }
    val categories = remember(allTemplates) {
        listOf("全部") + allTemplates.map { it.category.ifBlank { "通用" } }.distinct()
    }
    val filtered = remember(allTemplates, query, selectedCategory) {
        allTemplates.filter { tpl ->
            val catOk = selectedCategory == "全部" || tpl.category.ifBlank { "通用" } == selectedCategory
            val qOk = query.isBlank() || tpl.title.contains(query, true) || tpl.content.contains(query, true)
            catOk && qOk
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "提示词模板",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = LocalEditorialFontFamily.current,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        isCreating = true
                        editingTemplate = PromptTemplate(title = "", content = "", category = "通用")
                    },
                ) {
                    Icon(Icons.Filled.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("新建模板", style = MaterialTheme.typography.labelMedium)
                }
            }
            Spacer(Modifier.height(8.dp))
            ClaudeSearchPill(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索模板…",
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                categories.forEach { cat ->
                    ClaudeFilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = cat,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.id }) { tpl ->
                    val isCustom = tpl.id in userIds
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onInsert(tpl) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(tpl.title, style = MaterialTheme.typography.titleSmall)
                                    Surface(
                                        color = if (isCustom) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                                        shape = RoundedCornerShape(4.dp),
                                    ) {
                                        Text(
                                            if (isCustom) "${tpl.category} · 自定义" else tpl.category,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    tpl.content,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isCustom) {
                                IconButton(
                                    onClick = {
                                        isCreating = false
                                        editingTemplate = tpl
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Filled.Edit, "编辑模板", Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = {
                                        onSaveUserTemplates(userTemplates.filterNot { it.id == tpl.id })
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Filled.Delete, "删除模板", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingTemplate?.let { tpl ->
        var tTitle by remember(tpl.id) { mutableStateOf(tpl.title) }
        var tCategory by remember(tpl.id) { mutableStateOf(tpl.category) }
        var tContent by remember(tpl.id) { mutableStateOf(tpl.content) }
        AlertDialog(
            onDismissRequest = { editingTemplate = null },
            title = { Text(if (isCreating) "新建提示词模板" else "编辑提示词模板") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .imePadding(),
                ) {
                    OutlinedTextField(
                        value = tTitle,
                        onValueChange = { tTitle = it },
                        label = { Text("模板名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tCategory,
                        onValueChange = { tCategory = it },
                        label = { Text("分类（如 通用 / 开发 / 写作）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tContent,
                        onValueChange = { tContent = it },
                        label = { Text("提示词内容") },
                        minLines = 3,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = tTitle.isNotBlank() && tContent.isNotBlank(),
                    onClick = {
                        val saved = tpl.copy(
                            title = tTitle.trim(),
                            category = tCategory.trim().ifBlank { "通用" },
                            content = tContent,
                        )
                        val updated = if (isCreating) {
                            listOf(saved) + userTemplates
                        } else {
                            userTemplates.map { if (it.id == saved.id) saved else it }
                        }
                        onSaveUserTemplates(updated)
                        editingTemplate = null
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingTemplate = null }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SessionSettingsSheet(
    session: ChatSession?,
    globalEnabledTools: Set<String>,
    externalToolCount: Int,
    globalToolCount: Int,
    onSave: (temperature: Float?, topP: Float?, maxTokens: Int?, systemPrompt: String?, clearSystemPrompt: Boolean, toolProfile: String, reasoningEffortOverride: String?, thinkingBudgetOverride: Int?) -> Unit,
    onInsertBoundary: () -> Unit,
    onClearBoundary: () -> Unit,
    onDismiss: () -> Unit,
) {
    var sysPrompt by remember(session?.id) { mutableStateOf(session?.systemPrompt.orEmpty()) }
    var useCustomTemp by remember(session?.id) { mutableStateOf(session?.temperature != null) }
    var tempVal by remember(session?.id) { mutableStateOf(session?.temperature ?: 0.7f) }
    var useCustomTopP by remember(session?.id) { mutableStateOf(session?.topP != null) }
    var topPVal by remember(session?.id) { mutableStateOf(session?.topP ?: 0.95f) }
    var maxTokensVal by remember(session?.id) { mutableStateOf(session?.maxTokens) }
    var toolProfileVal by remember(session?.id) { mutableStateOf(session?.toolProfile.orEmpty()) }
    var reasoningOverrideVal by remember(session?.id) { mutableStateOf(session?.reasoningEffortOverride) }
    var thinkingBudgetVal by remember(session?.id) { mutableStateOf(session?.thinkingBudgetOverride) }
    val draftToolCount = remember(toolProfileVal, globalEnabledTools, externalToolCount, globalToolCount) {
        if (toolProfileVal.isBlank()) {
            globalToolCount
        } else {
            ToolsetProfiles.resolveEnabledTools(toolProfileVal, globalEnabledTools).size +
                if (ToolsetProfiles.allowsExternalTools(toolProfileVal)) externalToolCount else 0
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "会话设置",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = LocalEditorialFontFamily.current,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Normal,
                ),
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("会话系统提示词", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (sysPrompt.isNotBlank()) {
                    TextButton(onClick = { sysPrompt = "" }) { Text("清空") }
                }
            }
            OutlinedTextField(
                value = sysPrompt,
                onValueChange = { sysPrompt = it },
                placeholder = { Text("留空则沿用全局系统提示词…") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (useCustomTemp) String.format(Locale.US, "Temperature：%.2f", tempVal) else "Temperature：默认",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                ClaudeFilterChip(
                    selected = !useCustomTemp,
                    onClick = { useCustomTemp = !useCustomTemp },
                    label = if (useCustomTemp) "恢复默认" else "自定义",
                )
            }
            if (useCustomTemp) {
                Slider(
                    value = tempVal,
                    onValueChange = { tempVal = (it * 20f).roundToInt() / 20f },
                    valueRange = 0f..2f,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (useCustomTopP) String.format(Locale.US, "Top-P：%.2f", topPVal) else "Top-P：默认",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                ClaudeFilterChip(
                    selected = !useCustomTopP,
                    onClick = { useCustomTopP = !useCustomTopP },
                    label = if (useCustomTopP) "恢复默认" else "自定义",
                )
            }
            if (useCustomTopP) {
                Slider(
                    value = topPVal,
                    onValueChange = { topPVal = (it * 20f).roundToInt() / 20f },
                    valueRange = 0.05f..1.0f,
                )
            }

            Text(
                "最大输出 Token：${maxTokensVal?.toString() ?: "默认"}",
                style = MaterialTheme.typography.titleSmall,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(null to "默认", 2048 to "2K", 4096 to "4K", 8192 to "8K", 16384 to "16K", 32768 to "32K").forEach { (v, lbl) ->
                    ClaudeFilterChip(
                        selected = maxTokensVal == v,
                        onClick = { maxTokensVal = v },
                        label = lbl,
                    )
                }
            }

            HorizontalDivider()

            Text("本会话推理强度", style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf<Pair<String?, String>>(
                    null to "跟随全局",
                    "off" to "关",
                    "minimal" to "极简",
                    "low" to "低",
                    "medium" to "中",
                    "high" to "高",
                    "xhigh" to "极高",
                    "max" to "极限",
                ).forEach { (lv, lbl) ->
                    val sel = if (lv == null) reasoningOverrideVal == null else reasoningOverrideVal.equals(lv, ignoreCase = true)
                    ClaudeFilterChip(
                        selected = sel,
                        onClick = { reasoningOverrideVal = lv },
                        label = lbl,
                    )
                }
            }

            Text(
                "思考预算 (Anthropic / Qwen)：${thinkingBudgetVal?.let { if (it >= 1024 && it % 1024 == 0) "${it / 1024}k" else "$it" } ?: "默认(auto)"}",
                style = MaterialTheme.typography.titleSmall,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val budgetEnabled = !reasoningOverrideVal.equals("off", ignoreCase = true)
                listOf<Pair<Int?, String>>(
                    null to "默认(auto)",
                    2048 to "2k",
                    4096 to "4k",
                    8192 to "8k",
                    16384 to "16k",
                    32768 to "32k",
                ).forEach { (budget, lbl) ->
                    ClaudeFilterChip(
                        selected = thinkingBudgetVal == budget,
                        onClick = { if (budgetEnabled) thinkingBudgetVal = budget },
                        label = lbl,
                        enabled = budgetEnabled,
                    )
                }
            }

            HorizontalDivider()

            Text("会话工具方案", style = MaterialTheme.typography.titleSmall)
            ToolsetProfilePicker(
                selectedProfileId = toolProfileVal,
                currentToolCount = draftToolCount,
                onSelectProfile = { toolProfileVal = it.id },
                compact = true,
                allowInheritOption = true,
                onSelectInherit = { toolProfileVal = "" },
            )

            HorizontalDivider()

            Text("上下文边界", style = MaterialTheme.typography.titleSmall)
            Text(
                "插入新上下文起点后，历史记录仍完整保留在屏幕上，但仅起点之后的新消息会发送给模型。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onInsertBoundary) {
                    Text("开启新上下文 (保留历史)")
                }
                if (session?.contextBoundaryMsgId != null) {
                    TextButton(onClick = onClearBoundary) {
                        Text("恢复完整上下文")
                    }
                }
            }

            HorizontalDivider()

            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onDismiss) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        onSave(
                            if (useCustomTemp) tempVal else null,
                            if (useCustomTopP) topPVal else null,
                            maxTokensVal,
                            sysPrompt.trim().ifBlank { null },
                            sysPrompt.isBlank(),
                            toolProfileVal,
                            reasoningOverrideVal,
                            thinkingBudgetVal,
                        )
                    },
                ) { Text("保存设置") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CharacterSheet(
    vm: AppViewModel,
    onPicked: (CharacterCard) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }
    var editingCard by remember { mutableStateOf<CharacterCard?>(null) }

    val chars by produceState<List<CharacterCard>>(initialValue = emptyList(), refreshTick) {
        value = withContext(Dispatchers.IO) { runCatching { CharacterRepo.list() }.getOrDefault(emptyList()) }
    }

    val charPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                        text.isNotBlank() && vm.importCharacter(text)
                    }.getOrDefault(false)
                }
                if (ok) {
                    refreshTick++
                    vm.toast.value = "角色卡已导入"
                } else {
                    vm.toast.value = "导入失败：JSON 格式不支持"
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "角色卡",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = LocalEditorialFontFamily.current,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = { charPicker.launch("*/*") }) {
                    Icon(Icons.Filled.Add, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("导入 JSON", style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.height(8.dp))
            if (chars.isEmpty()) {
                Text(
                    "暂无角色卡。导入 SillyTavern/Operit 格式 JSON（V2 data 包装或 V1 平铺均支持）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                ) {
                    itemsIndexed(chars, key = { idx, c -> "${idx}_${c.name}" }) { _, c ->
                        val avFile by produceState<File?>(initialValue = null, c.avatar, refreshTick) {
                            value = withContext(Dispatchers.IO) { CharacterRepo.avatarFile(c) }
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onPicked(c) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (avFile != null) {
                                AsyncImage(
                                    model = avFile,
                                    contentDescription = c.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(40.dp).clip(CircleShape),
                                )
                            } else {
                                CharAvatarFallback(c)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    c.description.ifBlank { "（无设定）" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { editingCard = c }) {
                                Icon(Icons.Filled.Edit, "编辑角色", Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { CharacterRepo.delete(c.name) }
                                        refreshTick++
                                        vm.toast.value = "已删除角色"
                                    }
                                },
                            ) {
                                Icon(Icons.Filled.Delete, "删除角色", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    editingCard?.let { c ->
        var eName by remember(c.name) { mutableStateOf(c.name) }
        var eDesc by remember(c.name) { mutableStateOf(c.description) }
        var ePers by remember(c.name) { mutableStateOf(c.personality) }
        var eFirst by remember(c.name) { mutableStateOf(c.firstMes) }
        var eAvatar by remember(c.name) { mutableStateOf(c.avatar) }

        val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                scope.launch {
                    val imported = withContext(Dispatchers.IO) {
                        runCatching {
                            val tmp = File(context.cacheDir, "avatar_tmp_${System.currentTimeMillis()}.png")
                            context.contentResolver.openInputStream(uri)?.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
                            val res = CharacterRepo.importAvatar(eName.ifBlank { c.name }, tmp)
                            tmp.delete()
                            res
                        }.getOrNull()
                    }
                    if (!imported.isNullOrBlank()) {
                        eAvatar = imported
                        vm.toast.value = "头像已更新"
                    }
                }
            }
        }

        AlertDialog(
            onDismissRequest = { editingCard = null },
            title = { Text("编辑角色卡") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(value = eName, onValueChange = { eName = it }, label = { Text("名字") }, singleLine = true)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = eDesc, onValueChange = { eDesc = it }, label = { Text("角色设定") }, minLines = 2)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = ePers, onValueChange = { ePers = it }, label = { Text("性格") })
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = eFirst, onValueChange = { eFirst = it }, label = { Text("开场白") }, minLines = 2)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { avatarPicker.launch("image/*") }) {
                        Icon(Icons.Filled.Add, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (eAvatar.isBlank()) "选择头像图片" else "已选头像：${eAvatar.take(16)}",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            val updated = c.copy(
                                name = eName.trim().ifBlank { c.name },
                                description = eDesc,
                                personality = ePers,
                                firstMes = eFirst,
                                avatar = eAvatar,
                            )
                            val ok = withContext(Dispatchers.IO) { vm.updateCharacter(c, updated) }
                            if (ok) {
                                refreshTick++
                                editingCard = null
                                vm.toast.value = "角色已更新"
                            } else {
                                vm.toast.value = "更新失败"
                            }
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editingCard = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun HtmlPreviewDialog(
    html: String,
    onDismiss: () -> Unit,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
                webViewRef = null
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        title = { Text("HTML 预览") },
        text = {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.blockNetworkLoads = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): WebResourceResponse? {
                                val url = request?.url?.toString().orEmpty()
                                return if (WorkspaceWebInterceptor.decideForOfflineOfficePreview(url) is WorkspaceWebInterceptor.InterceptDecision.PassThrough) {
                                    null
                                } else {
                                    WebResourceResponse(
                                        "text/plain",
                                        "UTF-8",
                                        403,
                                        "Forbidden",
                                        emptyMap(),
                                        ByteArrayInputStream(ByteArray(0)),
                                    )
                                }
                            }
                        }
                        tag = html
                        loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                        webViewRef = this
                    }
                },
                update = { wv ->
                    if (wv.tag != html) {
                        wv.tag = html
                        wv.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(420.dp),
            )
        },
    )
}

private data class ReplyDiffTarget(
    val title: String,
    val leftLabel: String,
    val leftText: String,
    val rightLabel: String,
    val rightText: String,
    val versionChoices: List<Pair<String, String>> = emptyList(),
    val initialLeftIndex: Int = 0,
    val initialRightIndex: Int = 1,
)

/** W18/W19 Claude Mobile 静谧空对话首页：赤陶星芒 + Anthropic Serif 温暖问候 + 无裁切边缘滚动快捷胶囊 */
@Composable
private fun EmptyHint(
    onQuickPrompt: (title: String, template: String, launchArena: Boolean) -> Unit,
    onOpenAssistantPresets: () -> Unit,
    onOpenWorkflows: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val editorialFont = LocalEditorialFontFamily.current
    val greeting = remember {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        when {
            hour < 5 -> "夜深了"
            hour < 9 -> "早上好"
            hour < 12 -> "上午好"
            hour < 14 -> "中午好"
            hour < 18 -> "下午好"
            hour < 23 -> "晚上好"
            else -> "夜深了"
        }
    }
    val quickChips = remember {
        listOf(
            "✨ 制作网页" to Triple(
                "制作网页",
                "请为我设计并编写一个完整的单文件 HTML 交互网页，主题是：{{主题|个人作品集展示页}}。要求视觉精致、排版舒适、支持移动端自适应，且不依赖外部 CDN。",
                false,
            ),
            "📄 分析文档" to Triple(
                "分析文档",
                "请帮我深度分析以下内容，提炼核心观点、关键风险与可执行行动清单：\n{{文档内容或工作区文件路径}}",
                false,
            ),
            "💻 写代码" to Triple(
                "写代码",
                "请用 {{编程语言|Kotlin}} 实现以下需求：{{具体功能描述}}。要求结构清晰、处理边界条件并附简要说明。",
                false,
            ),
            "⚡ 多步工作流" to null,
            "⚖️ 双模型对比" to Triple(
                "双模型对比",
                "{{输入要同时发给两个模型对比的问题或提示词}}",
                true,
            ),
            "🎭 智能体预设" to null,
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                top = if (compact) 8.dp else 24.dp,
                bottom = if (compact) 10.dp else 36.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ClaudeStarburstMark(size = if (compact) 28.dp else 38.dp, animate = false)
        Spacer(Modifier.height(if (compact) 10.dp else 16.dp))
        Text(
            text = greeting,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontFamily = editorialFont,
                fontSize = if (compact) 24.sp else 28.sp,
                lineHeight = if (compact) 30.sp else 36.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = (-0.3).sp,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
        Text(
            text = "今天想做点什么？",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(if (compact) 14.dp else 24.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(quickChips, key = { it.first }) { (label, promptSpec) ->
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    tonalElevation = 0.dp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            when {
                                promptSpec != null -> onQuickPrompt(promptSpec.first, promptSpec.second, promptSpec.third)
                                label.contains("工作流") -> onOpenWorkflows()
                                else -> onOpenAssistantPresets()
                            }
                        },
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** 隔离 1s 计时器的实时时间线包装，避免每秒触发 ChatScreen 根重组 */
@Composable
private fun LiveClaudeThoughtTimeline(
    turn: ChatRenderItem.AssistantTurn,
    isActiveRun: Boolean,
    autoCollapse: Boolean,
    pendingApproval: ApprovalRequest?,
    forceExpanded: Boolean,
    onConsumeForceExpanded: () -> Unit = {},
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit,
    onOpenWorkspaceFile: ((String) -> Unit)?,
    onOpenCheckpointDiff: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val shouldTick = isActiveRun && !turn.hasFinalProse
    var elapsedSec by remember(turn.leadMessageId) { mutableIntStateOf(0) }
    LaunchedEffect(turn.leadMessageId, shouldTick) {
        if (!shouldTick) return@LaunchedEffect
        val startAt = System.currentTimeMillis() - elapsedSec * 1000L
        while (true) {
            elapsedSec = ((System.currentTimeMillis() - startAt) / 1000L).toInt().coerceAtLeast(0)
            delay(1000L)
        }
    }
    ClaudeThoughtTimeline(
        turn = turn,
        isActiveRun = isActiveRun,
        liveElapsedSec = elapsedSec,
        autoCollapse = autoCollapse,
        pendingApproval = pendingApproval,
        forceExpanded = forceExpanded,
        onConsumeForceExpanded = onConsumeForceExpanded,
        onApproveOnce = onApproveOnce,
        onApproveSession = onApproveSession,
        onDeny = onDeny,
        onOpenWorkspaceFile = onOpenWorkspaceFile,
        onOpenCheckpointDiff = onOpenCheckpointDiff,
        modifier = modifier,
    )
}

/** 构造 Claude Mobile 极简单行 11sp 回复统计文案（聚合多轮 AssistantTurn 耗时与 Token） */
private fun formatQuietStatsCaption(turn: ChatRenderItem.AssistantTurn, session: ChatSession? = null): String {
    val msg = turn.anchorMessage
    val totalMs = if (turn.totalDurationMs > 0L) turn.totalDurationMs else msg.totalMs
    val inTok = if (turn.totalInputTokens > 0) turn.totalInputTokens.toLong() else msg.inputTokens
    val outTok = if (turn.totalOutputTokens > 0) turn.totalOutputTokens.toLong() else msg.outputTokens
    val cachedTok = if (turn.totalCachedTokens > 0) turn.totalCachedTokens.toLong() else msg.cachedTokens
    if (totalMs <= 0L && inTok <= 0L && outTok <= 0L) return ""
    val parts = ArrayList<String>(5)
    if (msg.firstTokenMs > 0L) {
        parts += String.format(Locale.US, "首包 %.1fs", msg.firstTokenMs / 1000.0)
    }
    if (inTok > 0L || outTok > 0L) {
        parts += when {
            inTok > 0L && outTok > 0L -> "${formatTok(inTok)}/${formatTok(outTok)} tok"
            outTok > 0L -> "${formatTok(outTok)} tok"
            else -> "${formatTok(inTok)} tok"
        }
    }
    val speed = if (totalMs > 0L && outTok > 0L) outTok * 1000L / totalMs else 0L
    if (speed > 0L) {
        parts += "$speed tok/s"
    }
    if (totalMs > 0L) {
        parts += String.format(Locale.US, "%.1fs", totalMs / 1000.0)
    }
    val costUsd = ModelPricing.estimateCostUsd(
        msg.model ?: session?.modelId,
        inTok,
        cachedTok,
        outTok,
    )
    if (costUsd > 0.0) {
        parts += ModelPricing.formatCost(costUsd)
    }
    return parts.joinToString(" · ")
}

private fun formatTok(n: Long): String = when {
    n >= 1000 -> String.format(Locale.US, "%.1fk", n / 1000.0)
    else -> n.toString()
}

private fun listWorkspaceFilesRecursive(root: File, maxDepth: Int, maxFiles: Int): List<WorkspaceRepo.Entry> {
    if (!root.exists() || !root.isDirectory) return emptyList()
    val out = ArrayList<WorkspaceRepo.Entry>()
    fun walk(dir: File, depth: Int) {
        if (depth > maxDepth || out.size >= maxFiles) return
        val children = dir.listFiles() ?: return
        children.sortedBy { it.name.lowercase() }.forEach { f ->
            if (out.size >= maxFiles) return
            if (f.name.startsWith(".")) return@forEach
            if (f.isDirectory) {
                walk(f, depth + 1)
            } else if (f.isFile) {
                val rel = runCatching { f.relativeTo(root).invariantSeparatorsPath }.getOrElse { f.name }
                out += WorkspaceRepo.Entry(
                    file = f,
                    name = f.name,
                    size = f.length(),
                    modified = f.lastModified(),
                    isDir = false,
                    relativePath = rel,
                )
            }
        }
    }
    walk(root, 0)
    return out
}

private fun codeExtOf(lang: String): String = when (lang) {
    "kotlin", "kt" -> "kt"
    "java" -> "java"
    "python", "py" -> "py"
    "javascript", "js" -> "js"
    "typescript", "ts" -> "ts"
    "html", "htm" -> "html"
    "css" -> "css"
    "json" -> "json"
    "xml" -> "xml"
    "svg" -> "svg"
    "yaml", "yml" -> "yaml"
    "markdown", "md" -> "md"
    "bash", "sh", "zsh", "shell", "shellscript" -> "sh"
    "sql" -> "sql"
    "go" -> "go"
    "rust", "rs" -> "rs"
    "c" -> "c"
    "cpp", "c++" -> "cpp"
    else -> "txt"
}

private fun String.takeOrNull(n: Int): String? = if (isEmpty()) null else take(n)

@Composable
private fun ImeScrollFollower(
    listState: LazyListState,
    targetIndex: Int,
    autoFollow: Boolean,
) {
    val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(imeBottomPx) {
        if (imeBottomPx > 0 && targetIndex > 0 && autoFollow && !listState.isScrollInProgress) {
            delay(60L)
            runCatching { listState.scrollToItem(targetIndex) }
        }
    }
}

@Composable
private fun AgentRunningCapsule(
    statusLabel: String,
    onClick: (() -> Unit)? = null,
    onStop: () -> Unit,
) {
    var runningElapsedSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val startAt = System.currentTimeMillis()
        while (true) {
            runningElapsedSec = (System.currentTimeMillis() - startAt) / 1000L
            delay(1000L)
        }
    }
    val elapsedFormatted = String.format(Locale.US, "%d:%02d", runningElapsedSec / 60, runningElapsedSec % 60)

    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            ClaudeStarburstMark(size = 14.dp, animate = true)
            Text(
                statusLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onClick != null) {
                Text(
                    text = "查看 ▸",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Text(
                elapsedFormatted,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = Mono,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
            )
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.9f),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onStop),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Icon(Icons.Filled.Stop, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onError)
                    Text("停止", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onError)
                }
            }
        }
    }
}

/** W19 粘性兜底权限审批条：当待审批属于后台会话或尚未落入当前可视流时展示，彻底杜绝跨会话审批死锁 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FallbackApprovalBar(
    req: ApprovalRequest,
    otherSessionTitle: String?,
    jumpLabel: String = "跳转会话",
    onJumpToSession: (() -> Unit)?,
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        tonalElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "权限审批 · ${req.toolCall.name}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onJumpToSession != null) {
                    TextButton(
                        onClick = onJumpToSession,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 28.dp),
                    ) {
                        Text(jumpLabel, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                    }
                }
            }
            if (!otherSessionTitle.isNullOrBlank()) {
                Text(
                    text = "来自后台会话「$otherSessionTitle」",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (req.reason.isNotBlank()) {
                Text(
                    text = req.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(
                    onClick = onDeny,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("拒绝", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onApproveSession,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("本会话允许", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
                Button(
                    onClick = onApproveOnce,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 34.dp),
                ) {
                    Text("允许一次", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun MiniTerminalStrip(isRunning: Boolean) {
    var showMiniTerm by remember { mutableStateOf(false) }
    var miniTermDismissed by remember { mutableStateOf(false) }
    val feed by TerminalFeed.lines.collectAsState()
    LaunchedEffect(isRunning, feed.size) {
        if (isRunning && feed.isNotEmpty()) miniTermDismissed = false
    }
    val showMiniCard = feed.isNotEmpty() && !miniTermDismissed && (isRunning || showMiniTerm)
    if (!showMiniCard) return

    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 170.dp)
            .background(Color(0xFF0A0E14))
            .clickable { showMiniTerm = !showMiniTerm },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ClaudeStarburstMark(size = 12.dp, animate = isRunning)
            Spacer(Modifier.width(6.dp))
            Text(
                if (showMiniTerm) "终端 ▾" else "终端 ▴",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF7EE787),
                fontFamily = Mono,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "${feed.size} 行",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF8B949E),
                fontFamily = Mono,
            )
            IconButton(
                onClick = {
                    TerminalFeed.clear()
                    showMiniTerm = false
                    miniTermDismissed = true
                },
                modifier = Modifier.size(26.dp),
            ) {
                Icon(Icons.Filled.Close, "关闭终端条", Modifier.size(14.dp), tint = Color(0xFF8B949E))
            }
        }
        val miniState = rememberLazyListState()
        LaunchedEffect(feed.size, showMiniTerm) {
            if (showMiniTerm && feed.isNotEmpty() && !miniState.isScrollInProgress) {
                runCatching { miniState.scrollToItem((feed.size - 1).coerceAtLeast(0)) }
            }
        }
        if (showMiniTerm) {
            LazyColumn(
                state = miniState,
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 10.dp, vertical = 2.dp),
            ) {
                items(feed.size) { i ->
                    val line = feed[i]
                    Text(
                        line,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = Mono),
                        color = when {
                            line.contains("] $ ") -> Color(0xFF7EE787)
                            line.contains("ERROR") -> Color(0xFFFF7B72)
                            else -> Color(0xFFC9D1D9)
                        },
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 0.5.dp),
                    )
                }
            }
        } else {
            Text(
                feed.last(),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = Mono),
                color = Color(0xFF8B949E),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArenaModelPickerSheet(
    slots: List<ArenaSlotConfig>,
    currentProviderId: String?,
    currentModelId: String,
    initialPrompt: String,
    isBusy: Boolean,
    onStart: (prompt: String, slotA: ArenaSlotConfig, slotB: ArenaSlotConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val defaultAIdx = remember(slots, currentProviderId, currentModelId) {
        slots.indexOfFirst { it.provider.id == currentProviderId && it.modelId == currentModelId }
            .takeIf { it >= 0 } ?: 0
    }
    val defaultBIdx = remember(slots, defaultAIdx) {
        val slotA = slots.getOrNull(defaultAIdx)
        slots.indexOfFirst {
            it != slotA && (it.modelId != slotA?.modelId || it.provider.id != slotA.provider.id)
        }.takeIf { it >= 0 } ?: if (slots.size > 1) (defaultAIdx + 1) % slots.size else 0
    }

    var slotAIdx by remember(slots, defaultAIdx) { mutableIntStateOf(defaultAIdx) }
    var slotBIdx by remember(slots, defaultBIdx) { mutableIntStateOf(defaultBIdx) }
    var pickingTarget by remember { mutableIntStateOf(0) } // 0 = A, 1 = B
    var promptText by remember(initialPrompt) { mutableStateOf(initialPrompt) }
    var searchQuery by remember { mutableStateOf("") }

    val slotA = slots.getOrNull(slotAIdx)
    val slotB = slots.getOrNull(slotBIdx)
    val indexedFiltered = remember(slots, searchQuery) {
        val q = searchQuery.trim()
        slots.mapIndexedNotNull { idx, slot ->
            if (q.isEmpty() ||
                slot.modelId.contains(q, ignoreCase = true) ||
                slot.provider.name.contains(q, ignoreCase = true)
            ) idx to slot else null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "双模型同屏对比",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = LocalEditorialFontFamily.current,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedTextField(
                value = promptText,
                onValueChange = { promptText = it },
                label = { Text("对比提问") },
                placeholder = { Text("输入要同时发给两个模型的提示词…") },
                minLines = 2,
                maxLines = 5,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val selA = pickingTarget == 0
                val selB = pickingTarget == 1
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (selA) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = if (selA) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { pickingTarget = 0 },
                ) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(
                            text = "模型 A",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selA) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = slotA?.modelId?.substringAfterLast('/') ?: "未选择",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = Mono,
                            color = if (selA) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = slotA?.provider?.name.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selA) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (selB) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = if (selB) BorderStroke(1.5.dp, MaterialTheme.colorScheme.tertiary) else null,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { pickingTarget = 1 },
                ) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(
                            text = "模型 B",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selB) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.tertiary,
                        )
                        Text(
                            text = slotB?.modelId?.substringAfterLast('/') ?: "未选择",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = Mono,
                            color = if (selB) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = slotB?.provider?.name.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selB) MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (slots.size > 6) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("筛选模型…", style = MaterialTheme.typography.bodySmall) },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(16.dp)) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Text(
                text = if (pickingTarget == 0) "点击下方列表选择「模型 A」：" else "点击下方列表选择「模型 B」：",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(indexedFiltered, key = { (idx, s) -> "${idx}_${s.provider.id}_${s.modelId}" }) { (idx, slot) ->
                    val isA = idx == slotAIdx
                    val isB = idx == slotBIdx
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = when {
                            isA || isB -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                            else -> MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                if (pickingTarget == 0) {
                                    slotAIdx = idx
                                    if (slotBIdx == idx && slots.size > 1) {
                                        slotBIdx = (idx + 1) % slots.size
                                    }
                                } else {
                                    slotBIdx = idx
                                    if (slotAIdx == idx && slots.size > 1) {
                                        slotAIdx = (idx + 1) % slots.size
                                    }
                                }
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            ModelLogo(slot.modelId, 22.dp)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = slot.modelId,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = Mono,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = slot.provider.name.ifBlank { slot.provider.id },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isA) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.primary,
                                ) {
                                    Text(
                                        text = "A",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            if (isB) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.tertiary,
                                ) {
                                    Text(
                                        text = "B",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiary,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = !isBusy && promptText.isNotBlank() && slotA != null && slotB != null,
                    onClick = {
                        if (slotA != null && slotB != null) {
                            onStart(promptText, slotA, slotB)
                        }
                    },
                ) {
                    Icon(Icons.AutoMirrored.Filled.CompareArrows, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("开始同屏对比")
                }
            }
        }
    }
}

@Composable
private fun CharAvatarFallback(c: CharacterCard) {
    Box(
        Modifier.size(40.dp).background(
            MaterialTheme.colorScheme.primaryContainer,
            CircleShape,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            c.name.takeOrNull(1) ?: "角",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}
