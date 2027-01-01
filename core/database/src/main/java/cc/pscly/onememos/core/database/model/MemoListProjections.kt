package cc.pscly.onememos.core.database.model

import cc.pscly.onememos.domain.model.MemoServerState
import cc.pscly.onememos.domain.model.MemoVisibility

data class MemoTagRow(
    val serverId: String?,
    val creator: String?,
    val visibility: MemoVisibility,
    val tagsText: String,
    val fallbackContent: String?,
)

data class LegacyMemoPair(
    val uuid: String,
    val serverState: MemoServerState,
    val content: String,
    val original: String,
)
