package cc.pscly.onememos.data.repository

import cc.pscly.onememos.core.database.dao.MemoDao
import cc.pscly.onememos.core.database.entity.MemoAttachmentEntity
import cc.pscly.onememos.core.database.entity.MemoEntity
import cc.pscly.onememos.core.database.model.MemoWithAttachments
import cc.pscly.onememos.data.mapper.toDomain
import cc.pscly.onememos.domain.derived.MemoDerivedFieldsDeriver
import cc.pscly.onememos.domain.model.Memo
import cc.pscly.onememos.domain.model.MemoAttachmentDraft
import cc.pscly.onememos.domain.model.MemoLocalVersion
import cc.pscly.onememos.domain.model.MemoLocation
import cc.pscly.onememos.domain.model.MemoServerState
import cc.pscly.onememos.domain.model.MemoSyncConflict
import cc.pscly.onememos.domain.model.MemoVisibility
import cc.pscly.onememos.domain.model.SyncStatus
import cc.pscly.onememos.domain.repository.MemoBrowseScope
import cc.pscly.onememos.domain.repository.MemoRepository
import cc.pscly.onememos.domain.repository.SettingsRepository
import cc.pscly.onememos.domain.sync.SyncScheduler
import cc.pscly.onememos.domain.tag.TagStat
import cc.pscly.onememos.domain.util.MemoTextRelation
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject

class MemoRepositoryImpl @Inject constructor(
    private val memoDao: MemoDao,
    private val settingsRepository: SettingsRepository,
    private val syncScheduler: SyncScheduler,
) : MemoRepository {
    private val versionJson by lazy { Gson() }

    private suspend fun defaultVisibilityForNewMemo(): MemoVisibility {
        val settings = settingsRepository.settings.first()
        // 未开启开发者模式2时，默认统一提交到“工作区”（PROTECTED），并且不暴露可见性选项。
        return if (settings.dev2Unlocked) settings.defaultVisibility else MemoVisibility.PROTECTED
    }

    private suspend fun nextSyncStatus(serverId: String?): SyncStatus {
        val settings = settingsRepository.settings.first()
        val bound = settings.serverUrl.isNotBlank() && settings.token.isNotBlank()
        return if (!bound && serverId.isNullOrBlank()) {
            SyncStatus.LOCAL_ONLY
        } else {
            SyncStatus.DIRTY
        }
    }

    override fun observeTagStats(limit: Int?): Flow<List<TagStat>> =
        memoDao.observeVisibleTagStats(settingsRepository, limit)

    override fun observeFoldedCopies(scope: MemoBrowseScope): Flow<Map<String, MemoServerState>> {
        if (scope == MemoBrowseScope.LocalOnly) return flowOf(emptyMap())
        return memoDao.observeLegacyPairs(scope == MemoBrowseScope.All, (scope as? MemoBrowseScope.Creator)?.creator.orEmpty())
            .distinctUntilChanged()
            .map { pairs -> pairs.filter { it.isDuplicate() }.associate { it.uuid to it.serverState } }
            .flowOn(Dispatchers.Default)
    }

    override suspend fun localVersions(uuid: String): List<MemoLocalVersion> =
        memoDao.localVersions(uuid).map { version ->
            MemoLocalVersion(
                content = version.content,
                editedAt = version.editedAt,
                similar = version.relation == MemoTextRelation.SIMILAR.name,
                attachments = versionJson.fromJson(version.attachmentsJson, Array<MemoAttachmentDraft>::class.java).toList(),
            )
        }

    override fun observeVersionMemoUuids(): Flow<Set<String>> =
        memoDao.observeVersionMemoUuids().map { it.toSet() }

    override fun observeMemos(): Flow<List<Memo>> =
        memoDao.observeMemos().map { list -> list.map { it.toDomain() } }

    override fun observeArchivedMemos(): Flow<List<Memo>> =
        memoDao.observeArchivedMemos().map { list -> list.map { it.toDomain() } }

    override fun observeAllMemos(): Flow<List<Memo>> =
        memoDao.observeAllMemos().map { list -> list.map { it.toDomain() } }

    override fun observeRecentMemos(limit: Int): Flow<List<Memo>> =
        memoDao.observeRecentMemos(limit).map { list -> list.map { it.toDomain() } }

    override fun observeMemosByCreatedAtRange(
        startInclusive: Long,
        endExclusive: Long,
    ): Flow<List<Memo>> =
        memoDao.observeMemosByCreatedAtRange(startInclusive, endExclusive)
            .map { list -> list.map { it.toDomain() } }

    override suspend fun listRecentEditedActiveMemos(limit: Int): List<Memo> =
        memoDao.listRecentEditedActiveMemos(limit).map { it.toDomain() }

    override suspend fun getMemo(uuid: String): Memo? {
        val id = uuid.trim()
        if (id.isBlank()) return null

        val byUuid = memoDao.getMemo(id)?.toDomain()
        if (byUuid != null) return byUuid
        return memoDao.getMemoByServerId(id)?.toDomain()
    }

    /** 旧版恢复记录即使修改正文、归档或置顶也只能由明确的上传操作解除保护。 */
    private suspend fun edit(
        uuid: String,
        keepTime: Boolean = false,
        requireExisting: Boolean = false,
        transform: (MemoWithAttachments) -> MemoWithAttachments,
    ) {
        val unboundStatus = nextSyncStatus(null)
        var schedule = false
        val changed = memoDao.editMemo(uuid, requireExisting) { before ->
            val after = transform(before)
            if (after == before) return@editMemo before
            val existing = before.memo
            val protected = MemoSyncConflict.isPending(existing.lastSyncError)
            schedule = !protected
            after.copy(
                memo = after.memo.copy(
                    updatedAt = if (keepTime) existing.updatedAt else System.currentTimeMillis(),
                    syncStatus = when {
                        protected -> SyncStatus.FAILED
                        existing.serverId.isNullOrBlank() -> unboundStatus
                        else -> SyncStatus.DIRTY
                    },
                    lastSyncError = existing.lastSyncError.takeIf { protected },
                ),
            )
        }
        if (changed && schedule) syncScheduler.requestSync()
    }

    override suspend fun archiveMemo(uuid: String) =
        edit(uuid) { it.copy(memo = it.memo.copy(serverState = MemoServerState.ARCHIVED)) }

    override suspend fun unarchiveMemo(uuid: String) =
        edit(uuid) { it.copy(memo = it.memo.copy(serverState = MemoServerState.NORMAL)) }

    override suspend fun setPinned(uuid: String, pinned: Boolean) =
        edit(uuid) { it.copy(memo = it.memo.copy(pinned = pinned)) }

    private fun MemoEntity.withText(text: String): MemoEntity {
        if (text == content) return this
        val derived = MemoDerivedFieldsDeriver.derive(text)
        return copy(
            content = text,
            plainPreview = derived.plainPreview,
            tagsText = derived.tagsText,
            derivedVersion = derived.derivedVersion,
            derivedAt = derived.derivedAt,
        )
    }

    override suspend fun updateMemoContent(uuid: String, content: String) =
        edit(uuid) { it.copy(memo = it.memo.withText(content)) }

    override suspend fun updateMemoContentSilent(uuid: String, content: String) =
        edit(uuid, keepTime = true) { it.copy(memo = it.memo.withText(content)) }

    override suspend fun createLocalMemo(
        content: String,
        resourceUris: List<String>,
    ): String = createLocalMemo(content = content, resourceUris = resourceUris, location = null)

    override suspend fun createLocalMemo(
        content: String,
        resourceUris: List<String>,
        location: MemoLocation?,
    ): String {
        val now = System.currentTimeMillis()
        val uuid = UUID.randomUUID().toString()
        val defaultVisibility = defaultVisibilityForNewMemo()
        val derived = MemoDerivedFieldsDeriver.derive(content = content, now = now)
        val usableLocation = location?.takeIf { it.isUsable }

        val memo = MemoEntity(
            uuid = uuid,
            serverId = null,
            creator = null,
            content = content,
            plainPreview = derived.plainPreview,
            tagsText = derived.tagsText,
            derivedVersion = derived.derivedVersion,
            derivedAt = derived.derivedAt,
            createdAt = now,
            updatedAt = now,
            serverState = MemoServerState.NORMAL,
            visibility = defaultVisibility,
            pinned = false,
            syncStatus = nextSyncStatus(serverId = null),
            lastSyncError = null,
            locationLatitude = usableLocation?.latitude,
            locationLongitude = usableLocation?.longitude,
            locationPlaceholder = usableLocation?.placeholder,
        )

        val attachments = resourceUris.mapIndexed { index, uri ->
            MemoAttachmentEntity(
                memoUuid = uuid,
                localUri = uri,
                remoteName = null,
                filename = null,
                mimeType = null,
                createdAt = now,
                sortOrder = index,
            )
        }

        memoDao.upsertMemoWithAttachments(memo = memo, attachments = attachments)
        syncScheduler.requestSync()
        return uuid
    }

    override suspend fun updateLocalMemo(uuid: String, content: String, resourceUris: List<String>) =
        updateMemoDraft(uuid, content, resourceUris.map { MemoAttachmentDraft(it, null, null, null, 0L) })

    override suspend fun updateMemoDraft(
        uuid: String,
        content: String,
        attachments: List<MemoAttachmentDraft>,
    ) = edit(uuid, requireExisting = true) { current ->
        val ordered = current.attachments.sortedWith(
            compareBy<MemoAttachmentEntity> { it.sortOrder }.thenBy { it.createdAt }.thenBy { it.id },
        )
        val now = System.currentTimeMillis()
        val updated = attachments.mapIndexed { index, draft ->
            val existing = ordered.firstOrNull {
                (!draft.localUri.isNullOrBlank() && it.localUri == draft.localUri) ||
                    (!draft.remoteName.isNullOrBlank() && it.remoteName == draft.remoteName)
            }
            MemoAttachmentEntity(
                memoUuid = uuid,
                localUri = draft.localUri ?: existing?.localUri,
                cacheUri = existing?.cacheUri,
                remoteName = existing?.remoteName ?: draft.remoteName,
                filename = draft.filename ?: existing?.filename,
                mimeType = draft.mimeType ?: existing?.mimeType,
                createdAt = draft.createdAt.takeIf { it > 0 } ?: existing?.createdAt ?: now,
                sortOrder = index,
            )
        }
        // 只改正文时保留附件行及缓存，不触发删除、重插和预取。
        val same = ordered.size == updated.size && ordered.indices.all { index ->
            ordered[index].copy(id = 0, sortOrder = index) == updated[index]
        }
        current.copy(memo = current.memo.withText(content), attachments = if (same) current.attachments else updated)
    }

    override suspend fun retryMemoSync(uuid: String) {
        val status = nextSyncStatus(null)
        if (status == SyncStatus.LOCAL_ONLY) return
        val changed = memoDao.editMemo(uuid) { current ->
            if (current.memo.syncStatus != SyncStatus.FAILED) current
            else current.copy(memo = current.memo.copy(syncStatus = SyncStatus.DIRTY, lastSyncError = null))
        }
        if (changed) syncScheduler.requestImmediateSync()
    }
}
