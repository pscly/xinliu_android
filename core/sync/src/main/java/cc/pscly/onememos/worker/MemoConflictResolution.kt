package cc.pscly.onememos.worker

import cc.pscly.onememos.core.database.entity.MemoAttachmentEntity
import cc.pscly.onememos.core.database.entity.MemoLocalVersionEntity
import cc.pscly.onememos.core.database.model.MemoWithAttachments
import cc.pscly.onememos.core.network.dto.MemoDto
import cc.pscly.onememos.domain.model.MemoAttachmentDraft
import cc.pscly.onememos.domain.util.MemoTextRelation
import cc.pscly.onememos.domain.util.MemoTextSimilarity
import com.google.gson.Gson

/** 远端较新时的纯决策函数，避免把网络、Room 和副本创建混在一起。 */
internal enum class MemoConflictAction {
    ACCEPT_REMOTE,
    KEEP_LOCAL_RECOVERY,
}

internal fun conflictActionFor(relation: MemoTextRelation): MemoConflictAction =
    when (relation) {
        MemoTextRelation.SAME -> MemoConflictAction.ACCEPT_REMOTE
        MemoTextRelation.SIMILAR,
        MemoTextRelation.DIFFERENT,
        -> MemoConflictAction.KEEP_LOCAL_RECOVERY
    }

/** 只比较同一个服务端编号的内容。未上传的文件也必须能找回，不能仅凭正文相同将其丢弃。 */
internal fun localVersionIfNeeded(local: MemoWithAttachments, remote: MemoDto): MemoLocalVersionEntity? {
    val memo = local.memo
    val relation = MemoTextSimilarity.relation(memo.content, remote.content.orEmpty())
    val names = remote.attachments.orEmpty().mapNotNull { it.name }.toSet()
    val missing = local.attachments
        .filter { !it.localUri.isNullOrBlank() && it.remoteName !in names }
        .sortedWith(compareBy<MemoAttachmentEntity> { it.sortOrder }.thenBy { it.createdAt }.thenBy { it.id })
        .map { MemoAttachmentDraft(it.localUri, null, it.filename, it.mimeType, it.createdAt) }
    if (conflictActionFor(relation) == MemoConflictAction.ACCEPT_REMOTE && missing.isEmpty()) return null
    return MemoLocalVersionEntity(
        memoUuid = memo.uuid,
        content = memo.content,
        editedAt = memo.updatedAt,
        relation = relation.name,
        attachmentsJson = Gson().toJson(missing),
    )
}
