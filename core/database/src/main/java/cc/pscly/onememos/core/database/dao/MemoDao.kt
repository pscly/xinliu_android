package cc.pscly.onememos.core.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import cc.pscly.onememos.core.database.entity.MemoAttachmentEntity
import cc.pscly.onememos.core.database.entity.MemoEntity
import cc.pscly.onememos.core.database.entity.MemoLocalVersionEntity
import cc.pscly.onememos.core.database.model.LegacyMemoPair
import cc.pscly.onememos.core.database.model.MemoTagRow
import cc.pscly.onememos.core.database.model.MemoWithAttachments
import cc.pscly.onememos.domain.model.SyncStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoDao {
    @Query(
        "SELECT serverId, creator, visibility, tagsText, " +
            "CASE WHEN derivedVersion < :version THEN content END AS fallbackContent " +
            "FROM memos ORDER BY updatedAt DESC LIMIT :limit",
    )
    fun observeTagRows(version: Int, limit: Int): Flow<List<MemoTagRow>>

    // 仅考虑旧版程序实际生成、已确认上传且没有附加文件的副本。原记录不可见则不折叠。
    @Query(
        """
        SELECT c.uuid, c.serverState, c.content, m.content AS original
        FROM memos AS c JOIN memos AS m
          ON m.serverId = substr(c.content, length('【冲突副本】原记录：') + 1,
                                instr(c.content, char(10)) - length('【冲突副本】原记录：') - 1)
        WHERE c.content LIKE '【冲突副本】原记录：memos/%'
          AND c.serverId IS NOT NULL AND c.serverId != m.serverId
          AND c.creator = m.creator AND c.visibility = m.visibility AND c.serverState = m.serverState
          AND (:allCreators OR (c.creator = :creator AND c.visibility != 'PUBLIC'))
          AND c.syncStatus = 'SYNCED' AND c.pinned = 0
          AND NOT EXISTS (SELECT 1 FROM memo_attachments a WHERE a.memoUuid = c.uuid)
        """,
    )
    fun observeLegacyPairs(allCreators: Boolean, creator: String): Flow<List<LegacyMemoPair>>

    @Query("SELECT * FROM memo_local_versions WHERE memoUuid = :uuid ORDER BY id DESC")
    suspend fun localVersions(uuid: String): List<MemoLocalVersionEntity>

    @Query("SELECT DISTINCT memoUuid FROM memo_local_versions")
    fun observeVersionMemoUuids(): Flow<List<String>>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM memo_local_versions " +
            "WHERE memoUuid = :uuid AND content = :content AND attachmentsJson = :attachmentsJson)",
    )
    suspend fun hasVersion(uuid: String, content: String, attachmentsJson: String): Boolean

    @Insert
    suspend fun insertVersion(version: MemoLocalVersionEntity)

    // 修改与读取使用同一事务，避免在网络同步回填 serverId 时把它覆盖成旧值。
    @Transaction
    suspend fun editMemo(
        uuid: String,
        requireExisting: Boolean = false,
        transform: (MemoWithAttachments) -> MemoWithAttachments,
    ): Boolean {
        val before = getMemo(uuid)
        if (before == null) {
            // 编辑器保存必须区分“没有改动”和“目标消失”，后者在界面保留输入。
            check(!requireExisting) { "记录不存在或已被删除" }
            return false
        }
        val after = transform(before)
        if (before == after) return false
        if (after.attachments == before.attachments) {
            updateMemo(after.memo)
        } else {
            upsertMemoWithAttachments(after.memo, after.attachments)
        }
        return true
    }

    // 不把整个队列的正文和附件常驻内存。逐项取最新快照，防止旧队列覆盖后续编辑。
    @Query(
        "SELECT uuid FROM memos WHERE syncStatus != 'SYNCED' " +
            "AND (lastSyncError IS NULL OR lastSyncError NOT LIKE '冲突待处理：%') ORDER BY createdAt, localId",
    )
    suspend fun pendingMemoUuids(): List<String>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM memos WHERE syncStatus = 'DIRTY' " +
            "AND (lastSyncError IS NULL OR lastSyncError NOT LIKE '冲突待处理：%'))",
    )
    suspend fun hasDirtyMemo(): Boolean

    @Query(
        "UPDATE memos SET syncStatus = 'SYNCING', lastSyncError = NULL WHERE uuid = :uuid " +
            "AND syncStatus != 'SYNCED' AND (lastSyncError IS NULL OR lastSyncError NOT LIKE '冲突待处理：%')",
    )
    suspend fun markSyncing(uuid: String): Int

    @Transaction
    suspend fun beginSync(uuid: String): MemoWithAttachments? =
        if (markSyncing(uuid) == 1) getMemo(uuid) else null

    // 创建请求可能在用户继续写入时返回，只回填标识，不能回写请求中的正文和状态。
    @Query(
        "UPDATE memos SET serverId = :name, creator = COALESCE(:creator, creator) " +
            "WHERE uuid = :uuid AND serverId IS :previous",
    )
    suspend fun bindServerId(uuid: String, previous: String?, name: String, creator: String?): Int

    @Query(
        "UPDATE memos SET syncStatus = :status, lastSyncError = :error " +
            "WHERE uuid = :uuid AND syncStatus = 'SYNCING'",
    )
    suspend fun finishSync(uuid: String, status: SyncStatus, error: String?): Int

    @Query(
        "UPDATE memo_attachments SET remoteName = :name, filename = :filename, mimeType = :type " +
            "WHERE id = :id AND memoUuid = :uuid AND localUri IS :uri",
    )
    suspend fun bindUploadedAttachment(
        id: Long, uuid: String, uri: String?, name: String, filename: String?, type: String?,
    ): Int

    /** 复核与写入在一个事务内。编辑、归档或删除发生在网络往返期间时，由下一轮处理。 */
    @Transaction
    suspend fun applyRemoteIfCurrent(
        expected: MemoEntity?,
        remote: MemoEntity,
        attachments: List<MemoAttachmentEntity>,
        version: MemoLocalVersionEntity?,
    ): Boolean {
        val currentRow = if (expected == null) {
            if (remote.serverId == null || getMemoEntityByServerId(remote.serverId) != null) return false
            if (getMemoEntity(remote.uuid) != null) return false
            null
        } else {
            val row = getMemo(expected.uuid) ?: return false
            if (row.memo != expected || expected.uuid != remote.uuid) return false
            row
        }
        if (version != null && !hasVersion(version.memoUuid, version.content, version.attachmentsJson)) {
            insertVersion(version)
        }
        // 远端只改正文时不重建附件。同步期间预取刚写入的缓存也要保留。
        val latest = currentRow?.attachments.orEmpty()
        val merged = attachments.map { file ->
            val current = latest.firstOrNull { it.remoteName == file.remoteName && it.id == file.id }
            if (current == null) file else file.copy(cacheUri = current.cacheUri, localUri = current.localUri)
        }
        if (merged == latest.sortedBy { it.sortOrder }) upsertMemo(remote)
        else upsertMemoWithAttachments(remote, merged)
        return true
    }

    @Transaction
    // 归档后应从“随笔”立即隐藏（即使还在同步中），归档列表可查看同步失败原因并可恢复。
    @Query("SELECT * FROM memos WHERE serverState != 'ARCHIVED' ORDER BY createdAt DESC")
    fun observeMemos(): Flow<List<MemoWithAttachments>>

    @Transaction
    @Query("SELECT * FROM memos WHERE serverState = 'ARCHIVED' ORDER BY createdAt DESC")
    fun observeArchivedMemos(): Flow<List<MemoWithAttachments>>

    @Transaction
    @Query("SELECT * FROM memos ORDER BY createdAt DESC")
    fun observeAllMemos(): Flow<List<MemoWithAttachments>>

    @Transaction
    @Query("SELECT * FROM memos ORDER BY updatedAt DESC LIMIT :limit")
    fun observeRecentMemos(limit: Int): Flow<List<MemoWithAttachments>>

    /**
     * 按 createdAt 的时间范围观察记录（用于 Profile 只加载“当前月”数据，避免订阅全量 memos）。
     *
     * 约定：endExclusive 为开区间，便于用 [monthStart, nextMonthStart) 表达整个月。
     */
    @Transaction
    @Query(
        "SELECT * FROM memos " +
            "WHERE createdAt >= :startInclusive AND createdAt < :endExclusive " +
            "ORDER BY createdAt ASC, localId ASC",
    )
    fun observeMemosByCreatedAtRange(
        startInclusive: Long,
        endExclusive: Long,
    ): Flow<List<MemoWithAttachments>>

    @Transaction
    @Query("SELECT * FROM memos WHERE serverState != 'ARCHIVED' ORDER BY createdAt DESC, localId DESC")
    fun pagingActiveAll(): PagingSource<Int, MemoWithAttachments>

    @Transaction
    @Query("SELECT * FROM memos WHERE serverState != 'ARCHIVED' AND serverId IS NULL ORDER BY createdAt DESC, localId DESC")
    fun pagingActiveLocalOnly(): PagingSource<Int, MemoWithAttachments>

    @Transaction
    @Query(
        "SELECT * FROM memos " +
            "WHERE serverState != 'ARCHIVED' " +
            "AND (serverId IS NULL OR (visibility != 'PUBLIC' AND creator = :creator)) " +
            "ORDER BY createdAt DESC, localId DESC",
    )
    fun pagingActiveForCreator(creator: String): PagingSource<Int, MemoWithAttachments>

    @Transaction
    @Query("SELECT * FROM memos WHERE serverState = 'ARCHIVED' ORDER BY createdAt DESC, localId DESC")
    fun pagingArchivedAll(): PagingSource<Int, MemoWithAttachments>

    @Transaction
    @Query("SELECT * FROM memos WHERE serverState = 'ARCHIVED' AND serverId IS NULL ORDER BY createdAt DESC, localId DESC")
    fun pagingArchivedLocalOnly(): PagingSource<Int, MemoWithAttachments>

    @Transaction
    @Query(
        "SELECT * FROM memos " +
            "WHERE serverState = 'ARCHIVED' " +
            "AND (serverId IS NULL OR (visibility != 'PUBLIC' AND creator = :creator)) " +
            "ORDER BY createdAt DESC, localId DESC",
    )
    fun pagingArchivedForCreator(creator: String): PagingSource<Int, MemoWithAttachments>

    @Transaction
    @Query("SELECT * FROM memos WHERE uuid = :uuid LIMIT 1")
    suspend fun getMemo(uuid: String): MemoWithAttachments?

    @Query("SELECT * FROM memos WHERE uuid = :uuid LIMIT 1")
    suspend fun getMemoEntity(uuid: String): MemoEntity?

    @Transaction
    @Query("SELECT * FROM memos WHERE serverId = :serverId LIMIT 1")
    suspend fun getMemoByServerId(serverId: String): MemoWithAttachments?

    @Query("SELECT * FROM memos WHERE serverId = :serverId LIMIT 1")
    suspend fun getMemoEntityByServerId(serverId: String): MemoEntity?

    @Transaction
    @Query(
        "SELECT * FROM memos " +
            "WHERE syncStatus != 'SYNCED' " +
            "AND (lastSyncError IS NULL OR lastSyncError NOT LIKE '冲突待处理：%') " +
            "ORDER BY createdAt ASC",
    )
    suspend fun listMemosNeedingSync(): List<MemoWithAttachments>

    @Query(
        "SELECT COUNT(1) FROM memos " +
            "WHERE syncStatus != 'SYNCED' " +
            "AND (lastSyncError IS NULL OR lastSyncError NOT LIKE '冲突待处理：%')",
    )
    fun observeMemosNeedingSyncCount(): Flow<Int>

    @Transaction
    @Query("SELECT * FROM memos WHERE serverState != 'ARCHIVED' ORDER BY createdAt DESC LIMIT :limit")
    suspend fun listRecentActiveMemos(limit: Int): List<MemoWithAttachments>

    @Transaction
    @Query("SELECT * FROM memos WHERE serverState != 'ARCHIVED' ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun listRecentEditedActiveMemos(limit: Int): List<MemoWithAttachments>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMemoIgnore(entity: MemoEntity): Long

    @Update
    suspend fun updateMemo(entity: MemoEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAttachments(entities: List<MemoAttachmentEntity>)

    @Query("DELETE FROM memo_attachments WHERE memoUuid = :memoUuid")
    suspend fun deleteAttachmentsForMemo(memoUuid: String)

    @Query("UPDATE memo_attachments SET cacheUri = :cacheUri WHERE memoUuid = :memoUuid AND remoteName = :remoteName")
    suspend fun updateAttachmentCacheUri(
        memoUuid: String,
        remoteName: String,
        cacheUri: String?,
    )

    @Query("UPDATE memo_attachments SET cacheUri = NULL")
    suspend fun clearAllAttachmentCacheUris()

    @Query("UPDATE memo_attachments SET cacheUri = NULL WHERE remoteName LIKE '%' || '/' || :remoteId")
    suspend fun clearAttachmentCacheUriByRemoteId(remoteId: String)

    @Query("DELETE FROM memos WHERE uuid = :uuid")
    suspend fun deleteMemo(uuid: String)

    /**
     * 以 uuid 作为业务唯一键进行 Upsert。
     *
     * 重要：不能使用 OnConflictStrategy.REPLACE，否则会触发“删除 + 插入”，在存在外键级联时会导致附件等子表被误删。
     */
    @Transaction
    suspend fun upsertMemo(entity: MemoEntity) {
        val insertedId = insertMemoIgnore(entity)
        if (insertedId != -1L) return

        val existing = getMemoEntity(entity.uuid) ?: return
        updateMemo(entity.copy(localId = existing.localId))
    }

    @Transaction
    suspend fun upsertMemoWithAttachments(
        memo: MemoEntity,
        attachments: List<MemoAttachmentEntity>,
    ) {
        upsertMemo(memo)
        deleteAttachmentsForMemo(memo.uuid)
        if (attachments.isNotEmpty()) {
            upsertAttachments(attachments)
        }
    }

    /**
     * 将一个“本地 uuid”迁移为“服务端 uuid（通常就是 memos/{id}）”。
     * 用于：CreateMemo 成功后，将记录重键到服务端 name，避免后续拉取出现重复。
     */
    @Transaction
    suspend fun replaceMemoUuid(
        oldUuid: String,
        newUuid: String,
        newServerId: String,
    ) {
        if (oldUuid == newUuid) {
            return
        }
        val existing = getMemo(oldUuid) ?: return

        val newMemo =
            existing.memo.copy(
                localId = 0,
                uuid = newUuid,
                serverId = newServerId,
            )

        val newAttachments =
            existing.attachments.map { a ->
                a.copy(
                    id = 0,
                    memoUuid = newUuid,
                )
            }

        upsertMemoWithAttachments(memo = newMemo, attachments = newAttachments)
        deleteMemo(oldUuid)
    }

    @Query("SELECT * FROM memos WHERE derivedVersion < :targetVersion ORDER BY localId ASC LIMIT :limit")
    suspend fun listMemosWithOutdatedDerivedFields(
        targetVersion: Int,
        limit: Int,
    ): List<MemoEntity>

    @Query("SELECT COUNT(1) FROM memos WHERE derivedVersion < :targetVersion")
    suspend fun countMemosWithOutdatedDerivedFields(targetVersion: Int): Int

    @Query(
        "UPDATE memos SET " +
            "plainPreview = :plainPreview, " +
            "tagsText = :tagsText, " +
            "derivedVersion = :derivedVersion, " +
            "derivedAt = :derivedAt " +
            "WHERE localId = :localId",
    )
    suspend fun updateDerivedFields(
        localId: Long,
        plainPreview: String,
        tagsText: String,
        derivedVersion: Int,
        derivedAt: Long,
    )
}
