package cc.pscly.onememos.domain.settings

/** 仅在用户主动确认后执行。返回值永远不携带凭据、用户正文或服务器异常原文。 */
fun interface MemoSyncCheck {
    suspend fun run(): MemoCheckResult
}

enum class MemoCheckStatus {
    SUCCESS, BUSY, UNAVAILABLE, TIMEOUT, NETWORK, UNEXPECTED_RESPONSE, CLEANUP_UNCONFIRMED,
}

data class MemoCheckResult(
    val status: MemoCheckStatus,
    val elapsedMs: Long = 0,
    val reference: String? = null,
)
