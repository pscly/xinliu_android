package cc.pscly.onememos.domain.model

/** 仅保留在本机。恢复时补回缺失的本地附件，不解绑当前远端附件。 */
data class MemoLocalVersion(
    val content: String,
    val editedAt: Long,
    val similar: Boolean,
    val attachments: List<MemoAttachmentDraft>,
)
