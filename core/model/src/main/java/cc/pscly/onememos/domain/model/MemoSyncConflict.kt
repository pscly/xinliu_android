package cc.pscly.onememos.domain.model

/** 本地保留、等待用户决定是否上传的同步冲突标记。 */
object MemoSyncConflict {
    const val ERROR_PREFIX = "冲突待处理："

    fun isPending(error: String?): Boolean = error?.startsWith(ERROR_PREFIX) == true
}
