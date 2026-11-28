package cc.pscly.onememos.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import cc.pscly.onememos.core.database.OneMemosDatabase
import cc.pscly.onememos.core.database.entity.CollectionItemEntity
import cc.pscly.onememos.core.database.entity.TodoItemEntity
import cc.pscly.onememos.core.database.entity.TodoListEntity
import cc.pscly.onememos.core.database.entity.TodoOccurrenceEntity
import cc.pscly.onememos.core.database.entity.TodoSyncOutboxEntity
import cc.pscly.onememos.core.database.entity.TodoSyncStateEntity
import cc.pscly.onememos.core.network.CollectionItemOut
import cc.pscly.onememos.core.network.FlowSyncApi
import cc.pscly.onememos.core.network.FlowSyncMutation
import cc.pscly.onememos.core.network.FlowSyncPushRequest
import cc.pscly.onememos.core.network.FlowSyncRejected
import cc.pscly.onememos.core.network.FlowSyncPullResponse
import cc.pscly.onememos.core.network.SyncTodoListOut
import cc.pscly.onememos.core.network.TodoItemOut
import cc.pscly.onememos.core.network.SyncTodoOccurrenceOut
import cc.pscly.onememos.data.auth.FlowBackendCredentialStorage
import cc.pscly.onememos.domain.collections.shouldApplyRemote
import cc.pscly.onememos.domain.model.LoginMode
import cc.pscly.onememos.domain.repository.SettingsRepository
import cc.pscly.onememos.domain.sync.TodoReminderScheduler
import cc.pscly.onememos.domain.todo.TodoTagsTextCodec
import cc.pscly.onememos.domain.util.Hashing
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.ZoneOffset
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.UUID

@HiltWorker
class FlowTodoSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val db: OneMemosDatabase,
    private val flowSyncApi: FlowSyncApi,
    private val settingsRepository: SettingsRepository,
    private val flowBackendCredentialStorage: FlowBackendCredentialStorage,
    private val todoReminderScheduler: TodoReminderScheduler,
) : CoroutineWorker(appContext, params) {
    private val todoDao = db.todoDao()
    private val todoSyncDao = db.todoSyncDao()
    private val collectionDao = db.collectionDao()
    private val gson = Gson()

    private sealed interface StepResult {
        data class Ok(val hasMorePages: Boolean = false) : StepResult

        data class Stop(
            val decision: WorkerRetryPolicy.Decision.Classified,
        ) : StepResult
    }

    private fun resultFromDecision(decision: WorkerRetryPolicy.Decision.Classified): Result {
        return if (decision.retry) Result.retry() else Result.success()
    }

    override suspend fun doWork(): Result {
        val settings = settingsRepository.settings.first()
        if (settings.loginMode != LoginMode.BACKEND) return Result.success()
        val token = settings.token.trim()
        if (token.isBlank()) return Result.success()

        val ownerKey = currentOwnerKeyOrNull() ?: return Result.success()

        val startState = todoSyncDao.getSyncState(ownerKey) ?: TodoSyncStateEntity(ownerKey = ownerKey)
        todoSyncDao.upsertSyncState(startState.copy(running = true, lastError = null))

        val nowMs = System.currentTimeMillis()
        var lastError: String? = null
        // 已应用的远端变更需要重排提醒，即使队列仍有下一批待传内容。
        var shouldRescheduleReminders = false

        val result =
            try {
                when (val pushed = pushOutbox(ownerKey = ownerKey, token = token, runAttemptCount = runAttemptCount)) {
                    is StepResult.Ok -> {
                        when (val pulled = pullChanges(ownerKey = ownerKey, token = token, cursor = startState.cursor, runAttemptCount = runAttemptCount)) {
                            is StepResult.Ok -> {
                                shouldRescheduleReminders = true
                                val pending = todoSyncDao.hasPendingOutbox(ownerKey)
                                when {
                                    (pending && pushed.hasMorePages) || pulled.hasMorePages -> Result.retry()
                                    !pending -> Result.success()
                                    runAttemptCount < WorkerRetryPolicy.ATTEMPT_CAP -> Result.retry()
                                    else -> {
                                        lastError = "仍有待上传的更改，请稍后重试"
                                        Result.success()
                                    }
                                }
                            }

                            is StepResult.Stop -> {
                                lastError = pulled.decision.userMessage
                                shouldRescheduleReminders = !pulled.decision.retry
                                resultFromDecision(pulled.decision)
                            }
                        }
                    }

                    is StepResult.Stop -> {
                        lastError = pushed.decision.userMessage
                        shouldRescheduleReminders = !pushed.decision.retry
                        resultFromDecision(pushed.decision)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                when (val d = WorkerRetryPolicy.classify(err = e, runAttemptCount = runAttemptCount)) {
                    WorkerRetryPolicy.Decision.PropagateCancellation -> throw e
                    is WorkerRetryPolicy.Decision.Classified -> {
                        lastError = d.userMessage
                        shouldRescheduleReminders = !d.retry
                        resultFromDecision(d)
                    }
                }
            }

        todoSyncDao.finishSync(ownerKey, lastSyncAtMs = nowMs, lastError = lastError)

        if (shouldRescheduleReminders) {
            // 同步完成后重排一次提醒，确保服务端下发的 reminders/due/rrule 能落到系统通知。
            todoReminderScheduler.requestReschedule()
        }

        return result
    }

    private fun currentOwnerKeyOrNull(): String? {
        val cred = flowBackendCredentialStorage.get() ?: return null
        val username = cred.username.trim()
        if (username.isBlank()) return null
        return Hashing.sha256Hex(username.lowercase())
    }

    private suspend fun pushOutbox(
        ownerKey: String,
        token: String,
        runAttemptCount: Int,
    ): StepResult {
        val pending = todoSyncDao.listPendingOutbox(ownerKey = ownerKey, limit = PAGE_SIZE)
        if (pending.isEmpty()) return StepResult.Ok()

        val mutations =
            pending.map { row ->
                val data = decodeDataJsonOrNull(row.dataJson)
                FlowSyncMutation(
                    resource = row.resource,
                    op = row.op,
                    entityId = row.entityId,
                    clientUpdatedAtMs = row.clientUpdatedAtMs,
                    data = data,
                )
            }

        val resp =
            flowSyncApi.push(
                token = "Bearer $token",
                body = FlowSyncPushRequest(mutations = mutations),
                requestId = UUID.randomUUID().toString(),
            )

        if (!resp.isSuccessful) {
            val decision = WorkerRetryPolicy.classifyHttpCode(code = resp.code(), runAttemptCount = runAttemptCount)
            return StepResult.Stop(decision)
        }

        val payload = resp.body() ?: throw IOException("push 响应为空")
        val sent = pending.associateBy { it.resource to it.entityId }
        val consumed = db.withTransaction {
            var count = 0
            for (applied in payload.applied.orEmpty()) {
                val row = sent[applied.resource to applied.entityId] ?: continue
                if (todoSyncDao.getOutbox(ownerKey, row.resource, row.entityId) != row) continue
                todoSyncDao.deleteOutbox(ownerKey, row.resource, row.entityId)
                count++
            }
            for (rejected in payload.rejected.orEmpty()) {
                val row = sent[rejected.resource to rejected.entityId] ?: continue
                if (todoSyncDao.getOutbox(ownerKey, row.resource, row.entityId) != row) continue
                handleRejected(ownerKey, rejected)
                if (todoSyncDao.getOutbox(ownerKey, row.resource, row.entityId)?.state != STATE_PENDING) count++
            }
            count
        }

        // push 的 cursor 是全局事件位置；只有本机已应用的 pull 页面可以推进读游标。
        return StepResult.Ok(hasMorePages = pending.size == PAGE_SIZE && consumed == pending.size)
    }

    private suspend fun handleRejected(
        ownerKey: String,
        rejected: FlowSyncRejected,
    ) {
        val reason = rejected.reason.trim()
        val serverSnapshot = rejected.server
        if (reason.equals("conflict", ignoreCase = true) && serverSnapshot != null) {
            if (rejected.resource == RESOURCE_COLLECTION_ITEM) {
                handleCollectionConflict(ownerKey = ownerKey, entityId = rejected.entityId, server = serverSnapshot)
                return
            }
            applyServerSnapshot(ownerKey = ownerKey, resource = rejected.resource, server = serverSnapshot)
            todoSyncDao.markOutboxState(
                ownerKey = ownerKey,
                resource = rejected.resource,
                entityId = rejected.entityId,
                state = "REJECTED_CONFLICT",
                lastError = "conflict",
            )
        } else {
            todoSyncDao.markOutboxState(
                ownerKey = ownerKey,
                resource = rejected.resource,
                entityId = rejected.entityId,
                state = "REJECTED",
                lastError = reason.ifBlank { "rejected" },
            )
        }
    }

    private suspend fun applyServerSnapshot(
        ownerKey: String,
        resource: String,
        server: Map<String, Any?>,
    ) {
        val json = gson.toJson(server)
        when (resource) {
            RESOURCE_TODO_LIST -> {
                val dto = runCatching { gson.fromJson(json, SyncTodoListOut::class.java) }.getOrNull() ?: return
                todoDao.upsertList(dto.toEntity(ownerKey))
            }

            RESOURCE_TODO_ITEM -> {
                val dto = runCatching { gson.fromJson(json, TodoItemOut::class.java) }.getOrNull() ?: return
                todoDao.upsertItem(dto.toEntity(ownerKey))
            }

            RESOURCE_TODO_OCCURRENCE -> {
                val dto = runCatching { gson.fromJson(json, SyncTodoOccurrenceOut::class.java) }.getOrNull() ?: return
                todoDao.upsertOccurrence(dto.toEntity(ownerKey))
            }
        }
    }

    private suspend fun handleCollectionConflict(
        ownerKey: String,
        entityId: String,
        server: Map<String, Any?>,
    ) {
        val json = gson.toJson(server)
        val dto = runCatching { gson.fromJson(json, CollectionItemOut::class.java) }.getOrNull() ?: return

        val suffix = conflictSuffix()
        val conflictName = dto.name.ifBlank { "" }.let { name -> if (name.isBlank()) "_冲突_$suffix" else "${name}_冲突_$suffix" }
        val conflict =
            dto.toEntity(
                ownerKey = ownerKey,
                idOverride = UUID.randomUUID().toString(),
                nameOverride = conflictName,
                localOnly = true,
            )
        collectionDao.upsert(conflict)

        val local = collectionDao.getById(ownerKey = ownerKey, id = entityId)
        if (local == null) {
            todoSyncDao.markOutboxState(
                ownerKey = ownerKey,
                resource = RESOURCE_COLLECTION_ITEM,
                entityId = entityId,
                state = "REJECTED_CONFLICT",
                lastError = "conflict_no_local",
            )
            return
        }

        val nowMs = System.currentTimeMillis()
        val bumped = bumpClientUpdatedAtMs(nowMs = nowMs, localMs = local.clientUpdatedAtMs, serverMs = dto.clientUpdatedAtMs)
        val updatedLocal = local.copy(clientUpdatedAtMs = bumped, updatedAt = Instant.now().toString())
        collectionDao.upsert(updatedLocal)

        val data =
            buildCollectionUpsertData(updatedLocal)
                ?: run {
                    todoSyncDao.markOutboxState(
                        ownerKey = ownerKey,
                        resource = RESOURCE_COLLECTION_ITEM,
                        entityId = entityId,
                        state = "REJECTED",
                        lastError = "invalid_local_data",
                    )
                    return
                }
        todoSyncDao.upsertOutbox(
            TodoSyncOutboxEntity(
                ownerKey = ownerKey,
                resource = RESOURCE_COLLECTION_ITEM,
                entityId = entityId,
                op = OP_UPSERT,
                clientUpdatedAtMs = bumped,
                dataJson = gson.toJson(data),
                state = STATE_PENDING,
                lastError = null,
                createdAtMs = nowMs,
            ),
        )
    }

    private suspend fun pullChanges(
        ownerKey: String,
        token: String,
        cursor: Long,
        runAttemptCount: Int,
    ): StepResult {
        var current = cursor.coerceAtLeast(0L)
        var pages = 0

        while (pages < 20) {
            pages++
            val resp =
                flowSyncApi.pull(
                    token = "Bearer $token",
                    cursor = current,
                    limit = PAGE_SIZE,
                    requestId = UUID.randomUUID().toString(),
                )

            if (!resp.isSuccessful) {
                val decision = WorkerRetryPolicy.classifyHttpCode(code = resp.code(), runAttemptCount = runAttemptCount)
                return StepResult.Stop(decision)
            }

            val payload: FlowSyncPullResponse = resp.body() ?: throw IOException("pull 响应为空")
            if (payload.nextCursor < current || (payload.hasMore && payload.nextCursor == current)) {
                throw IOException("同步游标未前进")
            }
            val appliedPage = db.withTransaction {
                val complete = applyChanges(ownerKey, payload)
                if (complete) {
                    val state = todoSyncDao.getSyncState(ownerKey) ?: TodoSyncStateEntity(ownerKey = ownerKey)
                    todoSyncDao.upsertSyncState(state.copy(cursor = payload.nextCursor, running = true, lastError = null))
                }
                complete
            }
            // 页面中仍有本地待传记录时，保留游标，下一次上传处理完后重读这一页。
            if (!appliedPage) return StepResult.Ok()
            current = payload.nextCursor
            if (!payload.hasMore) return StepResult.Ok()
        }

        return StepResult.Ok(hasMorePages = true)
    }

    private suspend fun <T> remoteRowsWithoutPending(
        ownerKey: String,
        resource: String,
        rows: List<T>,
        id: (T) -> String,
    ): List<T> {
        if (rows.isEmpty()) return rows
        val pending = todoSyncDao.pendingIds(ownerKey, resource, rows.map(id)).toHashSet()
        return rows.filterNot { id(it) in pending }
    }

    private suspend fun applyChanges(
        ownerKey: String,
        payload: FlowSyncPullResponse,
    ): Boolean {
        val changes = payload.changes
        val nowIso = Instant.now().toString()
        val lists = remoteRowsWithoutPending(ownerKey, RESOURCE_TODO_LIST, changes.todoLists) { it.id }
        val items = remoteRowsWithoutPending(ownerKey, RESOURCE_TODO_ITEM, changes.todoItems) { it.id }
        val occurrences = remoteRowsWithoutPending(ownerKey, RESOURCE_TODO_OCCURRENCE, changes.todoOccurrences) { it.id }
        val collections = remoteRowsWithoutPending(ownerKey, RESOURCE_COLLECTION_ITEM, changes.collectionItems) { it.id }
        if (lists.isNotEmpty()) todoDao.upsertLists(lists.map { it.toEntity(ownerKey, fallbackUpdatedAt = nowIso) })
        if (items.isNotEmpty()) todoDao.upsertItems(items.map { it.toEntity(ownerKey, fallbackUpdatedAt = nowIso) })
        if (occurrences.isNotEmpty()) todoDao.upsertOccurrences(occurrences.map { it.toEntity(ownerKey, fallbackUpdatedAt = nowIso) })
        applyCollectionItems(ownerKey, collections)
        return lists.size == changes.todoLists.size && items.size == changes.todoItems.size &&
            occurrences.size == changes.todoOccurrences.size && collections.size == changes.collectionItems.size
    }

    private suspend fun applyCollectionItems(
        ownerKey: String,
        dtos: List<CollectionItemOut>,
    ) {
        dtos.forEach { dto ->
            val remote = dto.toEntity(ownerKey = ownerKey)
            val local = collectionDao.getById(ownerKey = ownerKey, id = dto.id)
            if (!shouldApplyRemote(
                    localClientUpdatedAtMs = local?.clientUpdatedAtMs,
                    localOnly = local?.localOnly == true,
                    remoteClientUpdatedAtMs = dto.clientUpdatedAtMs,
                )
            ) {
                return@forEach
            }
            collectionDao.upsert(remote)
        }
    }

    private fun CollectionItemOut.toEntity(
        ownerKey: String,
        idOverride: String? = null,
        nameOverride: String? = null,
        localOnly: Boolean = false,
    ): CollectionItemEntity =
        CollectionItemEntity(
            ownerKey = ownerKey,
            id = idOverride ?: id,
            itemType = itemType,
            parentId = parentId,
            name = nameOverride ?: name,
            color = color,
            refType = refType,
            refId = refId,
            sortOrder = sortOrder,
            clientUpdatedAtMs = clientUpdatedAtMs,
            createdAt = createdAt,
            updatedAt = updatedAt,
            deletedAt = deletedAt,
            localOnly = localOnly,
            refLocalUuid = null,
        )

    private fun buildCollectionUpsertData(entity: CollectionItemEntity): Map<String, Any?>? {
        val itemType = entity.itemType.trim()
        if (itemType.isBlank()) return null
        if (entity.localOnly) return null

        return buildMap {
            put("item_type", itemType)
            put("parent_id", entity.parentId)
            put("name", entity.name)
            put("color", entity.color)
            put("sort_order", entity.sortOrder)

            val refType = entity.refType?.trim().orEmpty()
            val refId = entity.refId?.trim().orEmpty()
            if (itemType == "note_ref") {
                if (refType.isBlank() || refId.isBlank()) return null
                put("ref_type", refType)
                put("ref_id", refId)
            }
        }
    }

    private fun bumpClientUpdatedAtMs(
        nowMs: Long,
        localMs: Long,
        serverMs: Long,
    ): Long {
        val maxSkewMs = 300_000L
        val candidate = maxOf(localMs + 1, serverMs + 1, nowMs)
        return minOf(candidate, nowMs + maxSkewMs)
    }

    private fun conflictSuffix(): String {
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss")
        return Instant.now().atZone(ZoneOffset.UTC).format(fmt)
    }

    private fun SyncTodoListOut.toEntity(
        ownerKey: String,
        fallbackUpdatedAt: String = Instant.EPOCH.toString(),
    ): TodoListEntity =
        TodoListEntity(
            ownerKey = ownerKey,
            id = id,
            name = name,
            color = color,
            sortOrder = sortOrder,
            archived = archived,
            deletedAt = deletedAt,
            clientUpdatedAtMs = clientUpdatedAtMs,
            updatedAt = updatedAt.ifBlank { fallbackUpdatedAt },
        )

    private fun TodoItemOut.toEntity(
        ownerKey: String,
        fallbackUpdatedAt: String = Instant.EPOCH.toString(),
    ): TodoItemEntity =
        TodoItemEntity(
            ownerKey = ownerKey,
            id = id,
            listId = listId,
            parentId = parentId,
            title = title,
            note = note,
            status = status,
            priority = priority,
            sortOrder = sortOrder,
            tagsJson = gson.toJson(tags),
            tagsText = TodoTagsTextCodec.encode(tags),
            remindersJson = gson.toJson(reminders),
            dueAtLocal = dueAtLocal,
            completedAtLocal = completedAtLocal,
            isRecurring = isRecurring,
            rrule = rrule,
            dtstartLocal = dtstartLocal,
            tzid = tzid,
            deletedAt = deletedAt,
            clientUpdatedAtMs = clientUpdatedAtMs,
            updatedAt = updatedAt.ifBlank { fallbackUpdatedAt },
        )

    private fun SyncTodoOccurrenceOut.toEntity(
        ownerKey: String,
        fallbackUpdatedAt: String = Instant.EPOCH.toString(),
    ): TodoOccurrenceEntity =
        TodoOccurrenceEntity(
            ownerKey = ownerKey,
            id = id,
            itemId = itemId,
            tzid = tzid,
            recurrenceIdLocal = recurrenceIdLocal,
            statusOverride = statusOverride,
            titleOverride = titleOverride,
            noteOverride = noteOverride,
            dueAtOverrideLocal = dueAtOverrideLocal,
            completedAtLocal = completedAtLocal,
            deletedAt = deletedAt,
            clientUpdatedAtMs = clientUpdatedAtMs,
            updatedAt = updatedAt.ifBlank { fallbackUpdatedAt },
        )

    private fun decodeDataJsonOrNull(dataJson: String?): Map<String, Any?>? {
        val raw = dataJson?.trim().orEmpty()
        if (raw.isBlank()) return null
        val type = object : TypeToken<Map<String, Any?>>() {}.type
        return runCatching { gson.fromJson<Map<String, Any?>>(raw, type) }.getOrNull()
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "one_memos_flow_todo_sync"
        const val TAG: String = "one_memos_flow_todo_sync"

        private const val PAGE_SIZE = 200
        private const val RESOURCE_TODO_LIST = "todo_list"
        private const val RESOURCE_TODO_ITEM = "todo_item"
        private const val RESOURCE_TODO_OCCURRENCE = "todo_occurrence"

        private const val RESOURCE_COLLECTION_ITEM = "collection_item"

        private const val OP_UPSERT = "upsert"
        private const val STATE_PENDING = "PENDING"
    }
}
