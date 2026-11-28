package cc.pscly.onememos.worker

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import cc.pscly.onememos.core.database.OneMemosDatabase
import cc.pscly.onememos.core.database.entity.TodoSyncOutboxEntity
import cc.pscly.onememos.core.database.entity.TodoSyncStateEntity
import cc.pscly.onememos.core.network.FlowSyncApi
import cc.pscly.onememos.core.network.FlowSyncApplied
import cc.pscly.onememos.core.network.FlowSyncChanges
import cc.pscly.onememos.core.network.FlowSyncPullResponse
import cc.pscly.onememos.core.network.FlowSyncPushRequest
import cc.pscly.onememos.core.network.FlowSyncPushResponse
import cc.pscly.onememos.core.network.FlowSyncRejected
import cc.pscly.onememos.core.network.SyncTodoListOut
import cc.pscly.onememos.data.auth.FlowBackendCredentialStorage
import cc.pscly.onememos.data.repository.TodoRepositoryImpl
import cc.pscly.onememos.data.settings.EncryptedTokenStorage
import cc.pscly.onememos.data.settings.SettingsRepositoryImpl
import cc.pscly.onememos.domain.model.AppSettings
import cc.pscly.onememos.domain.model.LoginMode
import cc.pscly.onememos.domain.repository.SettingsRepository
import cc.pscly.onememos.domain.sync.TodoReminderScheduler
import cc.pscly.onememos.domain.sync.TodoSyncScheduler
import cc.pscly.onememos.domain.util.Hashing
import java.io.IOException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class FlowTodoSyncWorkerTest {
    private lateinit var context: Context
    private lateinit var db: OneMemosDatabase
    private lateinit var credentials: FlowBackendCredentialStorage
    private lateinit var settings: SettingsRepository
    private lateinit var repo: TodoRepositoryImpl
    private val owner = Hashing.sha256Hex("test")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OneMemosDatabase::class.java).allowMainThreadQueries().build()
        credentials = FlowBackendCredentialStorage(context).apply { set("test", "test") }
        settings = object : SettingsRepository by SettingsRepositoryImpl(context, EncryptedTokenStorage(context)) {
            override val settings = flowOf(AppSettings(loginMode = LoginMode.BACKEND, token = "test"))
        }
        repo = TodoRepositoryImpl(db, settings, object : TodoSyncScheduler {
            override fun requestSync() = Unit
        }, credentials)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun appliedResponsePreservesEditMadeDuringPush() = checkEditDuringPush("applied")

    @Test
    fun rejectedResponsePreservesEditMadeDuringPush() = checkEditDuringPush("invalid")

    @Test
    fun conflictSnapshotPreservesEditMadeDuringPush() = checkEditDuringPush("conflict")

    private fun checkEditDuringPush(reason: String) = runBlocking {
        val id = repo.createList("原名", null)
        val original = requireNotNull(repo.getList(id))
        val sent = db.todoSyncDao().listPendingOutbox(owner, 1).single()
        val api = FakeFlowSyncApi(
            onPush = { body ->
                assertEquals(id, body.mutations.single().entityId)
                repo.updateList(original.copy(name = "新名字"))
                val snapshot = mapOf("id" to id, "name" to "远端旧快照", "updated_at" to "2026-01-01")
                if (reason == "applied") {
                    FlowSyncPushResponse(12, applied = listOf(FlowSyncApplied("todo_list", id)))
                } else {
                    FlowSyncPushResponse(12, rejected = listOf(FlowSyncRejected("todo_list", id, reason, snapshot)))
                }
            },
            onPull = { cursor ->
                val echo = SyncTodoListOut(id, "原名", 0, false, sent.clientUpdatedAtMs, "2026-01-01")
                FlowSyncPullResponse(cursor, 12, false, FlowSyncChanges(todoLists = listOf(echo)))
            },
        )
        val result = worker(api).doWork()
        assertEquals("新名字", repo.getList(id)?.name)
        val pending = db.todoSyncDao().listPendingOutbox(owner, 1).single()
        assertTrue(pending.dataJson.orEmpty().contains("新名字"))
        assertEquals(ListenableWorker.Result.retry(), result)
        assertEquals(0L, db.todoSyncDao().getSyncState(owner)?.cursor)

        // 用新的 Worker 读取持久化队列，模拟退避或进程重启后的下一轮。
        val retryApi = FakeFlowSyncApi(
            onPush = { body ->
                assertEquals("新名字", body.mutations.single().data?.get("name"))
                FlowSyncPushResponse(13, applied = listOf(FlowSyncApplied("todo_list", id)))
            },
            onPull = { cursor ->
                assertEquals(0L, cursor)
                val current = SyncTodoListOut(id, "新名字", 0, false, pending.clientUpdatedAtMs, "2026-01-01")
                FlowSyncPullResponse(cursor, 13, false, FlowSyncChanges(todoLists = listOf(current)))
            },
        )
        assertEquals(ListenableWorker.Result.success(), worker(retryApi).doWork())
        assertTrue(db.todoSyncDao().listPendingOutbox(owner, 1).isEmpty())
        assertEquals("新名字", repo.getList(id)?.name)
        assertEquals(13L, db.todoSyncDao().getSyncState(owner)?.cursor)
    }

    @Test
    fun pushAcknowledgementDoesNotSkipOtherDevicesChanges() = runBlocking {
        val id = repo.createList("本机清单", null)
        db.todoSyncDao().upsertSyncState(TodoSyncStateEntity(ownerKey = owner, cursor = 7))
        val api = FakeFlowSyncApi(
            onPush = { FlowSyncPushResponse(12, applied = listOf(FlowSyncApplied("todo_list", id))) },
            onPull = { cursor ->
                assertEquals(7L, cursor)
                val other = SyncTodoListOut("other", "另一台设备", 0, false, 1, "2026-01-01")
                FlowSyncPullResponse(cursor, 12, false, FlowSyncChanges(todoLists = listOf(other)))
            },
        )
        assertEquals(ListenableWorker.Result.success(), worker(api).doWork())
        assertEquals("另一台设备", repo.getList("other")?.name)
        assertTrue(db.todoSyncDao().listPendingOutbox(owner, 1).isEmpty())
        assertEquals(12L, db.todoSyncDao().getSyncState(owner)?.cursor)
    }

    @Test
    fun failedOutboxInsertRollsBackListEdit() = runBlocking {
        val id = repo.createList("原名", null)
        val original = requireNotNull(repo.getList(id))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_outbox BEFORE INSERT ON todo_sync_outbox " +
                "BEGIN SELECT RAISE(ABORT, 'test outbox insert failure'); END",
        )
        assertTrue(runCatching { repo.updateList(original.copy(name = "未提交")) }.isFailure)
        assertEquals("原名", repo.getList(id)?.name)
        assertTrue(db.todoSyncDao().listPendingOutbox(owner, 1).single().dataJson.orEmpty().contains("原名"))
    }

    @Test
    fun fullBatchContinuesFromPersistentOutbox() = runBlocking {
        repeat(201) { index ->
            db.todoSyncDao().upsertOutbox(
                TodoSyncOutboxEntity(owner, "todo_list", index.toString(), "delete", index.toLong()),
            )
        }
        val batches = mutableListOf<Int>()
        val api = FakeFlowSyncApi(
            onPush = { body ->
                batches += body.mutations.size
                FlowSyncPushResponse(12, applied = body.mutations.map { FlowSyncApplied(it.resource, it.entityId) })
            },
            onPull = { cursor -> FlowSyncPullResponse(cursor, 12, false, FlowSyncChanges()) },
        )
        assertEquals(ListenableWorker.Result.retry(), worker(api).doWork())
        assertEquals(1, db.todoSyncDao().listPendingOutbox(owner, 200).size)
        assertEquals(ListenableWorker.Result.success(), worker(api).doWork())
        assertEquals(listOf(200, 1), batches)
    }

    @Test
    fun pageFailureKeepsLastAppliedPullCursor() = runBlocking {
        val api = FakeFlowSyncApi(
            onPush = { error("没有待传记录") },
            onPull = { cursor ->
                if (cursor == 0L) FlowSyncPullResponse(0, 10, true, FlowSyncChanges())
                else throw IOException("分页请求中断")
            },
        )
        assertEquals(ListenableWorker.Result.retry(), worker(api).doWork())
        assertEquals(10L, db.todoSyncDao().getSyncState(owner)?.cursor)
    }

    private class FakeFlowSyncApi(
        val onPush: suspend (FlowSyncPushRequest) -> FlowSyncPushResponse,
        val onPull: suspend (Long) -> FlowSyncPullResponse,
    ) : FlowSyncApi {
        override suspend fun push(token: String, body: FlowSyncPushRequest, requestId: String?) =
            Response.success(onPush(body))

        override suspend fun pull(token: String, cursor: Long, limit: Int, requestId: String?) =
            Response.success(onPull(cursor))
    }

    private fun worker(api: FlowSyncApi): FlowTodoSyncWorker {
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = FlowTodoSyncWorker(
                appContext, workerParameters, db, api, settings, credentials,
                object : TodoReminderScheduler {
                    override fun requestReschedule() = Unit
                },
            )
        }
        return TestListenableWorkerBuilder<FlowTodoSyncWorker>(context).setWorkerFactory(factory).build()
    }
}
