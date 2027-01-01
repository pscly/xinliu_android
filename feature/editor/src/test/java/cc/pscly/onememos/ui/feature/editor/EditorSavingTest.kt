package cc.pscly.onememos.ui.feature.editor

import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import cc.pscly.onememos.domain.model.AppSettings
import cc.pscly.onememos.domain.model.Memo
import cc.pscly.onememos.domain.model.MemoAttachmentDraft
import cc.pscly.onememos.domain.model.MemoLocalVersion
import cc.pscly.onememos.domain.model.MemoServerState
import cc.pscly.onememos.domain.model.MemoVisibility
import cc.pscly.onememos.domain.model.SyncStatus
import cc.pscly.onememos.navigation.EditorKey
import cc.pscly.onememos.ui.filter.MemoFilterStore
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditorSavingTest {
    @get:Rule internal val mainDispatcherRule = MainDispatcherRule()
    private val memo = Memo(
        uuid = "memo", serverId = "memos/1", creator = "users/1", content = "原文",
        createdAt = 1L, updatedAt = 2L, serverState = MemoServerState.NORMAL,
        visibility = MemoVisibility.PRIVATE, pinned = false, syncStatus = SyncStatus.SYNCED,
        attachments = emptyList(), lastSyncError = null,
    )
    private val repository = FakeMemoRepository(memo)
    private fun editor(repo: FakeMemoRepository = repository) = EditorViewModel(
        memoRepository = repo,
        settingsRepository = FakeSettingsRepository(flowOf(AppSettings(autoInsertTimestamp = false))),
        cacheRepository = FakeCacheRepository(), syncScheduler = FakeSyncScheduler(),
        filterStore = MemoFilterStore(), savedStateHandle = SavedStateHandle(),
    )

    @Test fun saveAnimationDoesNotAllowADoubleSubmit() {
        val model = editor()
        model.onContentChange(TextFieldValue("只提交一次"))
        assertTrue(model.uiState.value.hasUnsavedChanges)
        model.save()
        model.save()
        assertEquals(listOf("只提交一次"), repository.saved)
        assertFalse(model.uiState.value.hasUnsavedChanges)
    }

    @Test fun unchangedRecordDoesNotCreateAnEdit() {
        val model = editor()
        model.bind(EditorKey(uuid = "memo"))
        model.enableEdit()
        model.save()
        assertTrue(repository.saved.isEmpty())
        assertFalse(model.uiState.value.hasUnsavedChanges)
    }

    @Test fun failedWriteKeepsDraftAndAllowsRetry() {
        val model = editor(FakeMemoRepository(memo, failSave = true))
        model.onContentChange(TextFieldValue("不能丢失的内容"))
        model.save()
        assertEquals("不能丢失的内容", model.uiState.value.content.text)
        assertTrue(model.uiState.value.canSave)
        assertTrue(model.uiState.value.saveError != null)
    }

    @Test fun restoringAVersionIsAnUnsavedEditUntilExplicitlySaved() {
        val file = MemoAttachmentDraft("file:///local.png", null, "local.png", "image/png", 10L)
        val version = MemoLocalVersion("此前的文本", 10L, true, listOf(file))
        repository.versions = listOf(version)
        val model = editor()
        model.bind(EditorKey(uuid = "memo"))
        model.restoreVersion(version)
        assertTrue(repository.saved.isEmpty())
        assertTrue(model.uiState.value.hasUnsavedChanges)
        assertEquals(file.localUri, model.uiState.value.attachments.single().localUri)
        model.onContentChange(TextFieldValue("未保存内容"))
        model.restoreVersion(version)
        assertEquals("未保存内容", model.uiState.value.content.text)
        model.save()
        assertEquals(listOf("未保存内容"), repository.saved)
    }
}
