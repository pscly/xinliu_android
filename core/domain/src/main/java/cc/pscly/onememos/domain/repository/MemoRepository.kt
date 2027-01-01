package cc.pscly.onememos.domain.repository

import cc.pscly.onememos.domain.model.Memo
import cc.pscly.onememos.domain.model.MemoAttachmentDraft
import cc.pscly.onememos.domain.model.MemoLocalVersion
import cc.pscly.onememos.domain.model.MemoLocation
import cc.pscly.onememos.domain.model.MemoServerState
import cc.pscly.onememos.domain.tag.TagStat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface MemoRepository {
    /** 历史同步副本仅在列表中折叠，不能修改原记录或服务端。 */
    fun observeFoldedCopies(scope: MemoBrowseScope): Flow<Map<String, MemoServerState>> = flowOf(emptyMap())

    /** 标签联想默认统计全部可见记录，首页只需最近一部分。 */
    fun observeTagStats(limit: Int? = null): Flow<List<TagStat>> = flowOf(emptyList())

    suspend fun localVersions(uuid: String): List<MemoLocalVersion> = emptyList()

    fun observeVersionMemoUuids(): Flow<Set<String>> = flowOf(emptySet())

    fun observeMemos(): Flow<List<Memo>>

    fun observeArchivedMemos(): Flow<List<Memo>>

    /**
     * 用于"标签联想/统计"等需求：需要看到全部记录（包含已归档）。
     */
    fun observeAllMemos(): Flow<List<Memo>>

    /**
     * 用于"标签联想/统计/启动推断 creator"等轻量场景：只看最近一部分记录，避免全量订阅导致启动卡顿。
     */
    fun observeRecentMemos(limit: Int): Flow<List<Memo>>

    /**
     * 用于 Profile：只加载时间范围内的记录（按 createdAt 正序），避免订阅全量 memos。
     *
     * 约定：endExclusive 为开区间，便于用 [monthStart, nextMonthStart) 表达整个月。
     */
    fun observeMemosByCreatedAtRange(startInclusive: Long, endExclusive: Long): Flow<List<Memo>>

    /**
     * 用于"极速记录-续写"：按更新时间倒序，列出最近编辑的（非归档）记录。
     */
    suspend fun listRecentEditedActiveMemos(limit: Int): List<Memo>

    suspend fun getMemo(uuid: String): Memo?

    suspend fun archiveMemo(uuid: String)

    suspend fun unarchiveMemo(uuid: String)

    /**
     * 更新置顶状态（本地优先：先落库，再由统一同步推送）。
     * memo 不存在时静默忽略。
     */
    suspend fun setPinned(uuid: String, pinned: Boolean)

    suspend fun updateMemoContent(uuid: String, content: String)

    /**
     * 更新正文但不刷新用于时间线排序的 [cc.pscly.onememos.domain.model.Memo.updatedAt]
     *（关系注释写/剥，ADR 0013）。仍会重算 plainPreview/tags 并标记需同步。
     * 默认空实现：测试 Fake 可不覆写；正式实现见 MemoRepositoryImpl。
     */
    suspend fun updateMemoContentSilent(uuid: String, content: String) = Unit

    suspend fun createLocalMemo(
        content: String,
        resourceUris: List<String>,
    ): String

    /**
     * 带位置信息的创建（上游 memos v0.31.0 `Location`）。
     *
     * 默认实现忽略 [location]，保证既有测试 Fake 不需要改动；
     * 正式实现见 MemoRepositoryImpl。
     */
    suspend fun createLocalMemo(
        content: String,
        resourceUris: List<String>,
        location: MemoLocation?,
    ): String = createLocalMemo(content = content, resourceUris = resourceUris)

    suspend fun updateLocalMemo(
        uuid: String,
        content: String,
        resourceUris: List<String>,
    )

    /**
     * 用于"编辑历史记录"的完整更新：允许同时更新内容与附件（增删/排序）。
     */
    suspend fun updateMemoDraft(
        uuid: String,
        content: String,
        attachments: List<MemoAttachmentDraft>,
    )

    /** 将本地保留的冲突副本重新排入同步队列。 */
    suspend fun retryMemoSync(uuid: String) = Unit
}
