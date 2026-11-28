package cc.pscly.onememos.ui.feature.quickcapture

import android.content.Context
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cc.pscly.onememos.domain.model.Memo
import cc.pscly.onememos.domain.location.MemoLocationProvider
import cc.pscly.onememos.domain.location.NoOpMemoLocationProvider
import cc.pscly.onememos.domain.model.QuickInsertTimeFormat
import cc.pscly.onememos.domain.repository.MemoRepository
import cc.pscly.onememos.domain.repository.SettingsRepository
import cc.pscly.onememos.ui.feature.quickcapture.draft.DraftAutoSaver
import cc.pscly.onememos.ui.feature.quickcapture.draft.QuickCaptureDraft
import cc.pscly.onememos.ui.feature.quickcapture.draft.QuickCaptureDraftAttachment
import cc.pscly.onememos.ui.feature.quickcapture.draft.QuickCaptureDraftStore
import cc.pscly.onememos.ui.feature.quickcapture.draft.draftAttachmentUri
import cc.pscly.onememos.ui.feature.quickcapture.draft.prepareMemoAttachmentUris
import cc.pscly.onememos.ui.util.AutoTagLineHider
import cc.pscly.onememos.ui.util.LeadingTimeStamp
import cc.pscly.onememos.ui.util.QuickInsertTimeFormatter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

data class QuickCaptureHistoryItem(
    val uuid: String,
    val preview: String,
    val updatedAt: Long,
)

data class QuickCaptureUiState(
    val content: TextFieldValue = TextFieldValue(""),
    val isSaving: Boolean = false,
    val error: String? = null,
    val editingUuid: String? = null,
    val hiddenAutoTagLines: List<String> = emptyList(),
    val history: List<QuickCaptureHistoryItem> = emptyList(),
    val quickInsertTimeEnabled: Boolean = false,
    val quickInsertTimeFormat: QuickInsertTimeFormat = QuickInsertTimeFormat.FULL_DATETIME,
    /** 新建时自动在正文开头插入当前时间（默认开启，来自设置）。 */
    val autoInsertTimestamp: Boolean = true,
    /** 新建时自动附加当前位置（默认开启，来自设置）。 */
    val autoAppendLocation: Boolean = true,
    val draftBannerVisible: Boolean = false,
    val draftOverwriteDialogVisible: Boolean = false,
    val draftAttachments: List<QuickCaptureDraftAttachment> = emptyList(),
    /**
     * 新建时已经展示在输入框里的自动时间戳行（含 `> ` 前缀）。
     *
     * 非空表示“已经让用户看见过”，保存时不再重复补 —— 用户手动删掉就尊重删除。
     */
    val autoStampLine: String? = null,
)

sealed interface QuickCaptureEvent {
    data object Saved : QuickCaptureEvent
}

@HiltViewModel
class QuickCaptureViewModel @Inject constructor(
    private val memoRepository: MemoRepository,
    private val settingsRepository: SettingsRepository,
    private val locationProvider: MemoLocationProvider = NoOpMemoLocationProvider,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {
    // 只去掉行尾空格/Tab，不吞掉换行（否则用户很难插入换行/空行）。
    private fun trimTrailingSpacesOnly(text: String): String =
        text.trimEnd { it == ' ' || it == '\t' }

    /** 新建态只播种一次时间戳，避免设置反复变化时覆盖用户输入。 */
    private var stampSeeded = false

    /**
     * 新建时把自动时间戳放进输入框（浅色显示、可手动删除）：光标落在时间戳后的空行。
     *
     * 仅在“新建 + 开关开启 + 内容为空”时执行，不会覆盖草稿或已输入内容；
     * 进入“续写/编辑上一条”时会清空 [QuickCaptureUiState.autoStampLine]，避免误判。
     */
    private fun maybeSeedStamp() {
        if (stampSeeded) return
        val state = _uiState.value
        if (!state.editingUuid.isNullOrBlank()) return
        if (!state.autoInsertTimestamp) return
        if (state.content.text.isNotBlank()) return
        val stamp =
            QuickInsertTimeFormatter.buildQuotedLine(
                epochMillis = System.currentTimeMillis(),
                format = state.quickInsertTimeFormat,
            )
        val seeded = "$stamp\n\n"
        stampSeeded = true
        _uiState.update { current ->
            if (!current.editingUuid.isNullOrBlank() || current.content.text.isNotBlank()) {
                current
            } else {
                current.copy(
                    content = TextFieldValue(text = seeded, selection = TextRange(seeded.length)),
                    autoStampLine = stamp,
                )
            }
        }
    }

    private val defaultAutoTagKeywords: List<String> = AutoTagLineHider.parseKeywords(null)

    private val _uiState = MutableStateFlow(QuickCaptureUiState())
    val uiState: StateFlow<QuickCaptureUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<QuickCaptureEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<QuickCaptureEvent> = _events.asSharedFlow()

    private val draftStore: QuickCaptureDraftStore by lazy { QuickCaptureDraftStore(appContext) }
    private val draftAutoSaver: DraftAutoSaver by lazy {
        DraftAutoSaver(
            scope = viewModelScope,
            save = { text, attachments ->
                saveDraftFromAutoSaver(text = text, attachments = attachments)
            },
        )
    }

    private val draftWriteEnabled = AtomicBoolean(true)
    private var pendingOverwriteContent: TextFieldValue? = null

    init {
        viewModelScope.launch {
            settingsRepository.settings.collectLatest { settings ->
                _uiState.update {
                    it.copy(
                        quickInsertTimeEnabled = settings.quickInsertTimeEnabled,
                        quickInsertTimeFormat = settings.quickInsertTimeFormat,
                        autoInsertTimestamp = settings.autoInsertTimestamp,
                        autoAppendLocation = settings.autoAppendLocation,
                    )
                }
                // 预热定位：保存时只取缓存，避免阻塞“盖”动作。
                if (settings.autoAppendLocation) locationProvider.prime()
                // 新建：把自动时间戳先放进输入框（浅色显示、可手动删除）。
                maybeSeedStamp()
            }
        }

        refreshDraftBannerOnStart()
    }

    fun updateContent(value: TextFieldValue) {
        val state = _uiState.value
        if (isDraftEnabled(state) && shouldAskOverwriteConfirm(state, incomingText = value.text)) {
            pendingOverwriteContent = value
            _uiState.update { it.copy(draftOverwriteDialogVisible = true, error = null) }
            return
        }

        _uiState.update { it.copy(content = value, error = null) }
        if (isDraftEnabled(state) && draftWriteEnabled.get()) {
            // 只有自动时间戳时不写草稿，避免“只是打开了输入框”也弹「有草稿，可恢复」。
            draftAutoSaver.onTextChanged(if (LeadingTimeStamp.bodyIsBlank(value.text)) "" else value.text)
        }
    }

    fun refreshHistory(limit: Int = 20) {
        viewModelScope.launch {
            runCatching { memoRepository.listRecentEditedActiveMemos(limit = limit) }
                .onSuccess { memos ->
                    _uiState.update { it.copy(history = memos.map { memo -> memo.toHistoryItem() }, error = null) }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(error = e.message?.take(200) ?: "加载历史失败") }
                }
        }
    }

    fun insertCurrentTimeStamp() {
        val state = _uiState.value
        if (state.isSaving) return

        val now = System.currentTimeMillis()
        val stampLine = QuickInsertTimeFormatter.buildQuotedLine(now, state.quickInsertTimeFormat)
        val next = insertLineAtSelection(value = state.content, line = stampLine)
        updateContent(next)
    }

    private fun insertLineAtSelection(
        value: TextFieldValue,
        line: String,
    ): TextFieldValue {
        val text = value.text
        val rawStart = value.selection.start
        val rawEnd = value.selection.end
        val start = minOf(rawStart, rawEnd).coerceIn(0, text.length)
        val end = maxOf(rawStart, rawEnd).coerceIn(0, text.length)

        val needsLeadingNewLine = start > 0 && text.getOrNull(start - 1) != '\n'
        val insertText =
            buildString {
                if (needsLeadingNewLine) append('\n')
                append(line)
                append("\n\n")
            }

        val nextText = text.replaceRange(start, end, insertText)
        val nextCursor = start + insertText.length
        return TextFieldValue(text = nextText, selection = TextRange(nextCursor))
    }

    fun editPrevious() {
        val state = _uiState.value
        if (state.isSaving) return

        // 避免误触“续写”覆盖了当前正在写的内容。
        if (state.editingUuid.isNullOrBlank() &&
            (!LeadingTimeStamp.bodyIsBlank(state.content.text) || state.draftAttachments.isNotEmpty())
        ) {
            _uiState.update { it.copy(error = "当前已有内容，先点“盖”保存或“取消”退出。") }
            return
        }

        viewModelScope.launch {
            runCatching { memoRepository.listRecentEditedActiveMemos(limit = 1).firstOrNull() }
                .onSuccess { memo ->
                    if (memo == null) {
                        _uiState.update { it.copy(error = "暂无可续写记录") }
                    } else {
                        applyMemoForEdit(memo)
                    }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(error = e.message?.take(200) ?: "续写失败") }
                }
        }
    }

    fun loadForEdit(uuid: String) {
        val state = _uiState.value
        if (state.isSaving) return

        viewModelScope.launch {
            runCatching { memoRepository.getMemo(uuid) }
                .onSuccess { memo ->
                    if (memo == null) {
                        _uiState.update { it.copy(error = "记录不存在或已被删除") }
                    } else {
                        applyMemoForEdit(memo)
                    }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(error = e.message?.take(200) ?: "加载失败") }
                }
        }
    }

    fun save() {
        val state = _uiState.value
        if (state.isSaving) return

        val visible = trimTrailingSpacesOnly(state.content.text)
        val uuid = state.editingUuid

        if (uuid.isNullOrBlank()) {
            // 只有自动时间戳 = 没写正文：直接关闭，避免生成“只有时间戳”的空笔记。
            if (LeadingTimeStamp.bodyIsBlank(visible) && state.draftAttachments.isEmpty()) {
                // 空内容直接关闭，避免误触后还要手动返回
                _events.tryEmit(QuickCaptureEvent.Saved)
                return
            }
        } else {
            if (LeadingTimeStamp.bodyIsBlank(visible)) {
                _uiState.update { it.copy(error = "内容不能为空") }
                return
            }
        }

        val content =
            if (!uuid.isNullOrBlank() && state.hiddenAutoTagLines.isNotEmpty()) {
                AutoTagLineHider.merge(visibleText = visible, hiddenLines = state.hiddenAutoTagLines)
            } else {
                visible
            }

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, error = null) }
            try {
                if (uuid.isNullOrBlank()) {
                    val now = System.currentTimeMillis()
                    val contentToSave =
                        when {
                            // 输入框里已经展示过时间戳：保存不再补，尊重用户手动删除。
                            state.autoStampLine != null -> content
                            // 正文开头已有时间戳行（例如草稿里带着）：不重复添加
                            LeadingTimeStamp.lineEndOrNull(content) != null -> content
                            state.autoInsertTimestamp ->
                                QuickInsertTimeFormatter.withLeadingStamp(
                                    content = content,
                                    epochMillis = now,
                                    format = state.quickInsertTimeFormat,
                                )
                            else -> content
                        }
                    val location =
                        if (state.autoAppendLocation) locationProvider.latestOrNull() else null
                    val attachmentUris = state.draftAttachments.map { draftAttachmentUri(appContext.filesDir, it) }
                    memoRepository.createLocalMemo(
                        content = contentToSave,
                        resourceUris = prepareMemoAttachmentUris(appContext.filesDir, attachmentUris),
                        location = location,
                    )
                    if (isDraftEnabled(state)) {
                        clearDraftAfterLocalMemoSaved()
                    }
                } else {
                    memoRepository.updateMemoContent(uuid = uuid, content = content)
                }
                _events.tryEmit(QuickCaptureEvent.Saved)
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message?.take(200) ?: "保存失败") }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    private fun applyMemoForEdit(memo: Memo) {
        disableDraft()
        val split = AutoTagLineHider.split(text = memo.content, keywords = defaultAutoTagKeywords)
        val visible = split.visibleText
        _uiState.update {
            it.copy(
                content = TextFieldValue(text = visible, selection = TextRange(visible.length)),
                editingUuid = memo.uuid,
                hiddenAutoTagLines = split.hiddenLines,
                error = null,
                // 续写已有记录：不再播种新时间戳。
                autoStampLine = null,
            )
        }
    }

    fun restoreDraft() {
        val state = _uiState.value
        if (!isDraftEnabled(state) || state.isSaving || !state.draftBannerVisible) return

        viewModelScope.launch {
            val draft = runCatching { draftStore.loadDraft() }.getOrNull()
            if (draft == null) {
                _uiState.update { it.copy(error = "草稿暂时无法读取，可重试或清空草稿") }
                return@launch
            }

            if (!isDraftEnabled(_uiState.value) || !_uiState.value.draftBannerVisible) return@launch
            val text = draft.text
            pendingOverwriteContent = null
            draftAutoSaver.seedSaved(text, draft.attachments)
            draftWriteEnabled.set(true)
            _uiState.update {
                it.copy(
                    content = TextFieldValue(text = text, selection = TextRange(text.length)),
                    draftBannerVisible = false,
                    draftOverwriteDialogVisible = false,
                    draftAttachments = draft.attachments,
                    error = null,
                    // 草稿内容替换了输入框：清掉“已播种”标记，保存时按“已有时间戳不重复添加”处理。
                    autoStampLine = null,
                )
            }
        }
    }

    fun clearDraft() {
        val state = _uiState.value
        if (!isDraftEnabled(state)) return

        viewModelScope.launch {
            draftAutoSaver.clearSavedDraft { draftStore.clearDraft() }
            draftWriteEnabled.set(true)
            _uiState.update { it.copy(draftBannerVisible = false, draftOverwriteDialogVisible = false, draftAttachments = emptyList()) }
        }
    }

    fun confirmOverwriteAndApplyPending() {
        val pendingText = pendingOverwriteContent
        pendingOverwriteContent = null

        draftWriteEnabled.set(true)
        _uiState.update { it.copy(draftBannerVisible = false, draftOverwriteDialogVisible = false, error = null) }

        if (pendingText != null) {
            _uiState.update { it.copy(content = pendingText, error = null) }
            draftAutoSaver.onTextChanged(pendingText.text)
            viewModelScope.launch { flushDraftNowSuspend() }
        }
    }

    fun dismissOverwriteDialog() {
        pendingOverwriteContent = null
        _uiState.update { it.copy(draftOverwriteDialogVisible = false) }
    }

    fun flushDraftNow() {
        viewModelScope.launch { flushDraftNowSuspend() }
    }

    override fun onCleared() {
        runCatching {
            runBlocking {
                kotlinx.coroutines.withContext(NonCancellable) {
                    flushDraftNowSuspend()
                }
            }
        }
        super.onCleared()
    }

    private fun refreshDraftBannerOnStart() {
        val state = _uiState.value
        if (!isDraftEnabled(state)) {
            draftWriteEnabled.set(true)
            _uiState.update { it.copy(draftBannerVisible = false, draftOverwriteDialogVisible = false) }
            return
        }

        val exists = draftStore.hasDraftFile()
        draftWriteEnabled.set(!exists)
        _uiState.update { it.copy(draftBannerVisible = exists, draftOverwriteDialogVisible = false) }
    }

    private fun disableDraft() {
        pendingOverwriteContent = null
        draftWriteEnabled.set(true)
        draftAutoSaver.cancel()
        _uiState.update { it.copy(draftBannerVisible = false, draftOverwriteDialogVisible = false, draftAttachments = emptyList()) }
    }

    private fun isDraftEnabled(state: QuickCaptureUiState): Boolean = state.editingUuid.isNullOrBlank()

    private fun shouldAskOverwriteConfirm(
        state: QuickCaptureUiState,
        incomingText: String? = null,
    ): Boolean {
        if (!isDraftEnabled(state)) return false
        if (draftWriteEnabled.get()) return false
        if (!state.draftBannerVisible) return false
        if (state.draftOverwriteDialogVisible) return true
        if (incomingText != null && incomingText != state.content.text) return true
        return false
    }

    private suspend fun flushDraftNowSuspend() {
        val state = _uiState.value
        if (!isDraftEnabled(state)) return
        if (!draftWriteEnabled.get()) return
        draftAutoSaver.flushNow()
    }

    private suspend fun saveDraftFromAutoSaver(
        text: String,
        attachments: List<QuickCaptureDraftAttachment>,
    ) {
        val state = _uiState.value
        if (!isDraftEnabled(state)) return
        if (!draftWriteEnabled.get()) return

        if (text.isBlank() && attachments.isEmpty()) {
            draftStore.clearPersistedDraft()
            _uiState.update { it.copy(draftBannerVisible = false) }
            return
        }

        draftStore.saveDraft(
            QuickCaptureDraft(
                schemaVersion = 1,
                updatedAt = 0L,
                text = text,
                attachments = attachments,
            ),
        )
    }

    private suspend fun clearDraftAfterLocalMemoSaved() {
        draftAutoSaver.clearSavedDraft { draftStore.clearDraft() }
        draftWriteEnabled.set(true)
        _uiState.update { it.copy(draftBannerVisible = false, draftAttachments = emptyList()) }
    }

    private fun Memo.toHistoryItem(): QuickCaptureHistoryItem {
        val visible = AutoTagLineHider.hideFast(text = content, keywords = defaultAutoTagKeywords)
        val preview = previewText(visible)
        return QuickCaptureHistoryItem(uuid = uuid, preview = preview, updatedAt = updatedAt)
    }

    private fun previewText(text: String): String {
        val normalized = text.replace("\r\n", "\n")
        val compact =
            normalized
                .replace("\n", " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        if (compact.isBlank()) return "（空白）"
        return compact.take(80)
    }
}
