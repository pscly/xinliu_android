package cc.pscly.onememos.worker

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import cc.pscly.onememos.core.database.OneMemosDatabase
import cc.pscly.onememos.core.database.entity.MemoAttachmentEntity
import cc.pscly.onememos.core.database.entity.MemoEntity
import cc.pscly.onememos.core.network.MemosApi
import cc.pscly.onememos.core.network.MemosCurrentUserResolver
import cc.pscly.onememos.core.network.dto.AttachmentDto
import cc.pscly.onememos.core.network.dto.EmptyDto
import cc.pscly.onememos.core.network.dto.ListMemosResponseDto
import cc.pscly.onememos.core.network.dto.MemoDto
import cc.pscly.onememos.data.repository.MemoRepositoryImpl
import cc.pscly.onememos.domain.model.AppSettings
import cc.pscly.onememos.domain.model.MemoServerState
import cc.pscly.onememos.domain.model.MemoSyncConflict
import cc.pscly.onememos.domain.model.MemoVisibility
import cc.pscly.onememos.domain.model.SyncStatus
import cc.pscly.onememos.domain.repository.CollectionsRepository
import cc.pscly.onememos.domain.repository.MemoBrowseScope
import cc.pscly.onememos.domain.repository.SettingsRepository
import cc.pscly.onememos.domain.sync.SyncScheduler
import cc.pscly.onememos.domain.tag.TagStat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resumeWithException

/** 走真实 Worker 与 Room，外部接口用可记录请求的替身，测试不连接真实账号。 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MemoSyncRoundTripTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, OneMemosDatabase::class.java).allowMainThreadQueries().build()
    private val dao = db.memoDao()
    private val local = MemoEntity(
        uuid = "local", serverId = "memos/1", creator = "users/1",
        content = "周五上午十点半在二楼开会，带上项目交付清单。",
        createdAt = 100, updatedAt = 200, serverState = MemoServerState.NORMAL,
        visibility = MemoVisibility.PRIVATE, pinned = false, syncStatus = SyncStatus.DIRTY, lastSyncError = null,
    )
    private var remote = MemoDto(
        name = local.serverId, creator = local.creator, content = local.content, state = "NORMAL",
        visibility = "PRIVATE", pinned = false, createTime = "1970-01-01T00:00:00.100Z",
        updateTime = "1970-01-01T00:00:01Z",
    )
    private val calls = mutableListOf<String>()
    private var duringGet: () -> Unit = {}
    private var duringCreate: () -> Unit = {}
    private val settings = proxy<SettingsRepository> {
        if (it == "getSettings") flowOf(AppSettings(serverUrl = "https://example.invalid", token = "test", currentUserCreator = "users/1"))
        else Unit
    }
    private val repository = MemoRepositoryImpl(dao, settings, proxy<SyncScheduler> { Unit })
    private val api = proxy<MemosApi> { method ->
        calls += method
        when (method) {
            "getMemo" -> { duringGet(); remote }
            "listMemos" -> ListMemosResponseDto(memos = emptyList())
            "createMemo" -> { duringCreate(); remote }
            "updateMemo" -> remote
            "createAttachmentRaw" -> throw java.io.FileNotFoundException("测试文件不存在")
            "setMemoAttachments" -> EmptyDto()
            else -> throw AssertionError(method)
        }
    }

    private inline fun <reified T> proxy(crossinline call: (String) -> Any): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            try {
                call(method.name)
            } catch (e: IOException) {
                // Java 动态代理会包装受检异常。像 Retrofit 一样从挂起点恢复为原始网络异常。
                (args.last() as Continuation<*>).resumeWithException(e)
                COROUTINE_SUSPENDED
            }
        } as T

    private suspend fun sync(): ListenableWorker.Result {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                MemosSyncWorker(appContext, workerParameters, dao, api, MemosCurrentUserResolver(api), settings, proxy<CollectionsRepository> { Unit })
        }
        val result = TestListenableWorkerBuilder<MemosSyncWorker>(context)
            .setWorkerFactory(factory)
            .setInputData(workDataOf(MemosSyncWorker.KEY_FOLLOWUP_SYNC to true))
            .build().doWork()
        if ("listMemos" in calls) assertEquals(ListenableWorker.Result.success(), result)
        return result
    }

    @org.junit.Before fun initWorkManager() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    @After fun close() {
        WorkManagerTestInitHelper.closeWorkDatabase()
        db.close()
    }

    @Test fun oldCopiesFoldOnlyForVisibleMatchingOriginalWithNoLocalAttachment() = runBlocking {
        val prefix = "【冲突副本】原记录：memos/1\n本地编辑时间：2026-12-01T10:00:00Z\n服务器更新时间：2026-12-01T10:01:00Z\n\n"
        val original = local.copy(syncStatus = SyncStatus.SYNCED)
        dao.upsertMemo(original)
        fun copy(id: String, body: String) = original.copy(uuid = id, serverId = "memos/$id", content = prefix + body)
        dao.upsertMemo(copy("exact", local.content))
        dao.upsertMemo(copy("different", "完全独立的内容"))
        dao.upsertMemo(copy("other", local.content).copy(creator = "users/2"))
        dao.upsertMemo(copy("archived", local.content).copy(serverState = MemoServerState.ARCHIVED))
        dao.upsertMemo(copy("pinned", local.content).copy(pinned = true))
        dao.upsertMemo(copy("dirty", local.content).copy(syncStatus = SyncStatus.DIRTY))
        dao.upsertMemoWithAttachments(copy("file", local.content), listOf(
            MemoAttachmentEntity(memoUuid = "file", localUri = "file:///a", remoteName = null, filename = "a", mimeType = null, createdAt = 1),
        ))
        val scope = MemoBrowseScope.Creator("users/1")
        assertEquals(mapOf("exact" to MemoServerState.NORMAL), repository.observeFoldedCopies(scope).first())
        assertTrue(repository.observeFoldedCopies(MemoBrowseScope.LocalOnly).first().isEmpty())
        assertTrue(repository.observeFoldedCopies(MemoBrowseScope.Creator("users/2")).first().isEmpty())
        dao.deleteMemo(local.uuid)
        assertTrue(repository.observeFoldedCopies(scope).first().isEmpty())
        assertEquals(7, dao.observeAllMemos().first().size)
    }

    @Test fun tagProjectionPreservesCountsVisibilityAndFallbackForOldRows() = runBlocking {
        dao.upsertMemo(local.copy(content = "#旧标签 #旧标签"))
        dao.upsertMemo(local.copy(uuid = "mine", serverId = null, tagsText = "\n旧标签\n新标签\n", derivedVersion = 1, updatedAt = 300))
        dao.upsertMemo(local.copy(uuid = "other", creator = "users/2", content = "#不可见"))
        dao.upsertMemo(local.copy(uuid = "public", visibility = MemoVisibility.PUBLIC, content = "#公开"))
        assertEquals(listOf(TagStat("旧标签", 2), TagStat("新标签", 1)), repository.observeTagStats().first())
        assertEquals(2, repository.observeTagStats(1).first().size)
    }

    @Test fun upgradingPausesUnsentOldCopiesWithoutChangingOtherRecords() = runBlocking {
        val old = "【冲突副本】原记录：memos/1\n本地编辑时间：2026-12-01T10:00:00Z\n服务器更新时间：2026-12-01T10:01:00Z\n\n原文"
        dao.upsertMemo(local.copy(uuid = "legacy", serverId = null, content = old))
        dao.upsertMemo(local.copy(uuid = "normal", serverId = null, content = "【冲突副本】我的普通笔记"))
        dao.upsertMemo(local.copy(syncStatus = SyncStatus.SYNCED, content = old))
        val sql = db.openHelper.writableDatabase
        sql.execSQL("DROP TABLE memo_local_versions")
        OneMemosDatabase.MIGRATION_12_13.migrate(sql)
        assertEquals(listOf("normal"), dao.pendingMemoUuids())
        assertEquals(old, dao.getMemoEntity("legacy")?.content)
        assertEquals(SyncStatus.SYNCED, dao.getMemoEntity(local.uuid)?.syncStatus)
        assertTrue(MemoSyncConflict.isPending(dao.getMemoEntity("legacy")?.lastSyncError))
        repository.retryMemoSync("legacy")
        assertTrue("legacy" in dao.pendingMemoUuids())
    }

    @Test fun missingFileCannotBeMarkedSyncedAndLostOnPull() = runBlocking {
        val missing = MemoAttachmentEntity(
            memoUuid = local.uuid, localUri = "file:///not-available.txt", remoteName = null,
            filename = "not-available.txt", mimeType = "text/plain", createdAt = 100,
        )
        dao.upsertMemoWithAttachments(local.copy(updatedAt = 2000), listOf(missing))
        sync()
        val result = dao.getMemo(local.uuid)!!
        assertEquals(SyncStatus.FAILED, result.memo.syncStatus)
        assertEquals(missing.localUri, result.attachments.single().localUri)
    }

    @Test fun sameNormalizedTextAcceptsRemoteMetadataWithoutCopy() = runBlocking {
        dao.upsertMemo(local.copy(content = local.content + "\r\n"))
        remote = remote.copy(pinned = true)
        sync()
        val result = dao.observeAllMemos().first().single()
        assertTrue(result.memo.pinned)
        assertEquals(remote.content, result.memo.content)
        assertTrue(repository.localVersions(local.uuid).isEmpty())
        assertEquals(listOf("getMemo", "listMemos"), calls)
    }

    @Test fun sameTextKeepsMissingLocalFileAndCurrentRemoteFilesSeparately() = runBlocking {
        val file = MemoAttachmentEntity(
            memoUuid = local.uuid, localUri = "file:///local.png", remoteName = null,
            filename = "local.png", mimeType = "image/png", createdAt = 100,
        )
        dao.upsertMemoWithAttachments(local, listOf(file))
        remote = remote.copy(attachments = listOf(AttachmentDto(name = "attachments/1")))
        sync()
        val result = dao.observeAllMemos().first().single()
        assertEquals("attachments/1", result.attachments.single().remoteName)
        assertEquals(file.localUri, repository.localVersions(local.uuid).single().attachments.single().localUri)
        assertEquals(listOf("getMemo", "listMemos"), calls)
    }

    @Test fun distinctEditsKeepSeparateVersionsWithUnmodifiedBodies() = runBlocking {
        remote = remote.copy(content = "其他设备上的版本")
        for (text in listOf("本地一", "本地二")) {
            dao.upsertMemo(local.copy(content = text))
            sync()
        }
        assertEquals(1, dao.observeAllMemos().first().size)
        val versions = repository.localVersions(local.uuid)
        assertEquals(listOf("本地二", "本地一"), versions.map { it.content })
        assertTrue(versions.none { it.similar })
        assertTrue(dao.pendingMemoUuids().isEmpty())
        dao.deleteMemo(local.uuid)
        assertTrue(repository.localVersions(local.uuid).isEmpty())
    }

    @Test fun stateChangesStillPatchAndRemovingLastAttachmentSendsEmptySet() = runBlocking {
        dao.upsertMemo(local.copy(updatedAt = 2000, serverState = MemoServerState.ARCHIVED))
        remote = remote.copy(attachments = listOf(AttachmentDto(name = "attachments/1")))
        sync()
        assertEquals(listOf("getMemo", "updateMemo", "setMemoAttachments", "listMemos"), calls)
    }

    @Test fun nearMatchKeepsOneTimelineEntryEvenOnRepeatedSync() = runBlocking {
        remote = remote.copy(content = local.content.replace("周五", "周六"))
        repeat(2) {
            dao.upsertMemo(local)
            sync()
        }
        assertEquals(1, dao.observeAllMemos().first().size)
        assertEquals(remote.content, dao.getMemoEntity(local.uuid)?.content)
        assertEquals(0, dao.listMemosNeedingSync().size)
        assertEquals(0, calls.count { it == "createMemo" })
        val version = repository.localVersions(local.uuid).single()
        assertTrue(version.similar)
        assertEquals(local.content, version.content)
        assertEquals(setOf(local.uuid), repository.observeVersionMemoUuids().first())
    }

    @Test fun unchangedBodyAndMetadataSkipAllWritesToServer() = runBlocking {
        dao.upsertMemo(local.copy(updatedAt = 2000))
        sync()
        assertEquals(listOf("getMemo", "listMemos"), calls)
        assertEquals(SyncStatus.SYNCED, dao.getMemoEntity(local.uuid)?.syncStatus)
    }

    @Test fun failedPreflightMustNotOverwriteUnknownRemote() = runBlocking {
        dao.upsertMemo(local)
        duringGet = { throw IOException("offline") }
        assertEquals(ListenableWorker.Result.retry(), sync())
        assertEquals(listOf("getMemo"), calls)
        assertEquals(SyncStatus.FAILED, dao.getMemoEntity(local.uuid)?.syncStatus)
    }

    @Test fun editingDuringGetIsNeverRolledBackOrSentFromStaleSnapshot() = runBlocking {
        dao.upsertMemo(local)
        duringGet = { runBlocking { repository.updateMemoContent(local.uuid, "同步期间写的新内容") } }
        sync()
        val edited = dao.getMemoEntity(local.uuid)
        assertEquals("同步期间写的新内容", edited?.content)
        assertEquals(SyncStatus.DIRTY, edited?.syncStatus)
        assertEquals(listOf("getMemo", "listMemos"), calls)
    }

    @Test fun concurrentEditDuringCreateKeepsServerIdAndRemainsDirty() = runBlocking {
        dao.upsertMemo(local.copy(serverId = null))
        duringCreate = { runBlocking { repository.updateMemoContent(local.uuid, "上传期间追加") } }
        sync()
        val edited = dao.getMemoEntity(local.uuid)
        assertEquals(local.serverId, edited?.serverId)
        assertEquals("上传期间追加", edited?.content)
        assertEquals(SyncStatus.DIRTY, edited?.syncStatus)
        assertEquals(1, calls.count { it == "createMemo" })
    }

    @Test fun editingArchivingAndPinningAnOldRecoveryKeepItLocalUntilConfirmed() = runBlocking {
        dao.upsertMemo(local.copy(serverId = null, syncStatus = SyncStatus.FAILED, lastSyncError = MemoSyncConflict.ERROR_PREFIX + "旧版本"))
        repository.updateMemoDraft(local.uuid, "只留本地", emptyList())
        repository.archiveMemo(local.uuid)
        repository.unarchiveMemo(local.uuid)
        repository.setPinned(local.uuid, true)
        assertTrue(dao.listMemosNeedingSync().isEmpty())
        repository.retryMemoSync(local.uuid)
        assertEquals("只留本地", dao.listMemosNeedingSync().single().memo.content)
    }

    @Test fun deletedWhileEditingMustNotReportSuccessfulSave() = runBlocking {
        dao.upsertMemo(local)
        dao.deleteMemo(local.uuid)
        val result = runCatching { repository.updateMemoDraft(local.uuid, "没有落库的改动", emptyList()) }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertTrue(dao.observeAllMemos().first().isEmpty())
    }

    @Test fun textEditPreservesLocationAndUnchangedSaveDoesNotQueue() = runBlocking {
        dao.upsertMemo(local.copy(syncStatus = SyncStatus.SYNCED, locationLatitude = 22.2, locationLongitude = 114.3))
        repository.updateMemoDraft(local.uuid, local.content, emptyList())
        assertTrue(dao.listMemosNeedingSync().isEmpty())
        repository.updateMemoDraft(local.uuid, "改过正文", emptyList())
        assertEquals(22.2, dao.getMemoEntity(local.uuid)?.locationLatitude)
    }

    @Test fun fullPullRetainsLocalFileReferencesAndRowIdentity() = runBlocking {
        val file = MemoAttachmentEntity(
            memoUuid = local.uuid, localUri = "content://test/image", cacheUri = "file:///cached",
            remoteName = "attachments/one", filename = "one.png", mimeType = "image/png", createdAt = 111,
        )
        dao.upsertMemoWithAttachments(local.copy(syncStatus = SyncStatus.SYNCED), listOf(file))
        val old = dao.getMemo(local.uuid)!!.attachments.single()
        val dto = remote.copy(content = "更新正文", attachments = listOf(
            AttachmentDto(name = file.remoteName, filename = file.filename, type = file.mimeType),
        ))
        assertTrue(upsertRemoteMemoFromDtoIfSafe(dto, dao, CreatorState("users/1")) {})
        val row = dao.getMemo(local.uuid)!!
        assertEquals("更新正文", row.memo.content)
        assertEquals(old, row.attachments.single())
        assertTrue(dao.localVersions(local.uuid).isEmpty())
        assertTrue(!upsertRemoteMemoFromDtoIfSafe(dto, dao, CreatorState("users/1")) {})
    }

    @Test fun timeoutAfterServerCommitRecoversByRequestedIdWithoutCreatingAgain() = runBlocking {
        val id = "e01c3531-ae90-4d55-8e55-f4c31640f3db"
        dao.upsertMemo(local.copy(uuid = id, serverId = null))
        remote = remote.copy(name = "memos/$id")
        duringCreate = { throw java.net.SocketTimeoutException("已提交，响应超时") }
        assertEquals(ListenableWorker.Result.success(), sync())
        val result = dao.getMemoEntity(id)!!
        assertEquals(remote.name, result.serverId)
        assertEquals(SyncStatus.SYNCED, result.syncStatus)
        sync()
        assertEquals(1, calls.count { it == "createMemo" })
        assertEquals(1, calls.count { it == "getMemo" })
    }

    @Test fun ambiguousUploadNeverAdoptsAnotherUsersMemo() = runBlocking {
        val id = "e01c3531-ae90-4d55-8e55-f4c31640f3db"
        dao.upsertMemo(local.copy(uuid = id, serverId = null))
        remote = remote.copy(name = "memos/$id", creator = "users/2")
        duringCreate = { throw java.net.SocketTimeoutException("响应超时") }
        assertEquals(ListenableWorker.Result.retry(), sync())
        val memo = dao.getMemoEntity(id)!!
        assertEquals(null, memo.serverId)
        assertEquals(SyncStatus.FAILED, memo.syncStatus)
        assertEquals(listOf("createMemo", "getMemo"), calls)
    }

    @Test fun oneTimedOutReadIsRetriedBeforeAnyWrite() = runBlocking {
        dao.upsertMemo(local.copy(updatedAt = 2000))
        duringGet = { if (calls.size == 1) throw java.net.SocketTimeoutException("读超时") }
        assertEquals(ListenableWorker.Result.success(), sync())
        assertEquals(listOf("getMemo", "getMemo", "listMemos"), calls)
        assertEquals(SyncStatus.SYNCED, dao.getMemoEntity(local.uuid)?.syncStatus)
    }

    @Test fun consecutiveReadTimeoutsDoNotEnableWrites() = runBlocking {
        dao.upsertMemo(local)
        duringGet = { throw java.net.SocketTimeoutException("读超时") }
        assertEquals(ListenableWorker.Result.retry(), sync())
        assertEquals(listOf("getMemo", "getMemo"), calls)
        assertEquals(SyncStatus.FAILED, dao.getMemoEntity(local.uuid)?.syncStatus)
    }

    @Test fun conflictResponseOnlyRecoversMatchingBody() = runBlocking {
        val id = "e01c3531-ae90-4d55-8e55-f4c31640f3db"
        dao.upsertMemo(local.copy(uuid = id, serverId = null))
        remote = remote.copy(name = "memos/$id", content = "不同正文")
        duringCreate = { throw retrofit2.HttpException(retrofit2.Response.error<Any>(409, "".toResponseBody())) }
        sync()
        assertEquals(null, dao.getMemoEntity(id)?.serverId)
        assertEquals(SyncStatus.FAILED, dao.getMemoEntity(id)?.syncStatus)
        assertEquals(listOf("createMemo", "getMemo"), calls)
        remote = remote.copy(content = local.content)
        assertEquals(ListenableWorker.Result.success(), sync())
        assertEquals(remote.name, dao.getMemoEntity(id)?.serverId)
        assertEquals(SyncStatus.SYNCED, dao.getMemoEntity(id)?.syncStatus)
    }

    @Test fun resettingTheConnectionRetriesOnlyTheRead() = runBlocking {
        dao.upsertMemo(local.copy(updatedAt = 2000))
        duringGet = { if (calls.size == 1) throw java.net.SocketException("Connection reset") }
        assertEquals(ListenableWorker.Result.success(), sync())
        assertEquals(listOf("getMemo", "getMemo", "listMemos"), calls)
    }

    @Test fun delayedCreateReceiptIsRereadWithoutRepeatingThePost() = runBlocking {
        val id = "e01c3531-ae90-4d55-8e55-f4c31640f3db"
        dao.upsertMemo(local.copy(uuid = id, serverId = null))
        remote = remote.copy(name = "memos/$id")
        duringCreate = { throw java.net.SocketTimeoutException("服务器已提交") }
        duringGet = { if (calls.count { it == "getMemo" } == 1) throw java.net.SocketTimeoutException("回执读取超时") }
        assertEquals(ListenableWorker.Result.success(), sync())
        assertEquals(listOf("createMemo", "getMemo", "getMemo", "listMemos"), calls)
        assertEquals(remote.name, dao.getMemoEntity(id)?.serverId)
        assertEquals(SyncStatus.SYNCED, dao.getMemoEntity(id)?.syncStatus)
    }
}
