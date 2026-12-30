package cc.pscly.onememos.worker

import cc.pscly.onememos.domain.util.MemoTextRelation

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
