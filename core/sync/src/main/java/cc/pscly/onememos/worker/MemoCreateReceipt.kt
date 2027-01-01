package cc.pscly.onememos.worker

import cc.pscly.onememos.core.network.MemosApi
import cc.pscly.onememos.core.network.MemosUrls
import cc.pscly.onememos.core.network.dto.CreateMemoRequestDto
import cc.pscly.onememos.core.network.dto.MemoDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import retrofit2.HttpException
import java.io.IOException

private val localMemoId = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}")

/**
 * Memos 0.31 的 CreateMemo 支持 memoId。对于本机生成的 UUID，首次提交和重试共用编号。
 * 断线或重复提交后，先核对服务器记录；不把猜测成功的请求当成已落库。
 */
internal suspend fun createMemoWithReceipt(
    api: MemosApi,
    serverBase: String,
    localUuid: String,
    creator: String,
    body: CreateMemoRequestDto,
    onRejected: () -> Unit = {},
): MemoDto {
    val id = localUuid.takeIf(localMemoId::matches)
    val url = MemosUrls.createMemo(serverBase) + if (id == null) "" else "?memoId=$id"
    try {
        return try {
            api.createMemo(url, body)
        } catch (e: HttpException) {
            // 兼容不支持位置字段的旧服务端，仅在明确拒绝参数时去掉位置重试。
            if (body.location == null || e.code() !in setOf(400, 422)) throw e
            api.createMemo(url, body.copy(location = null))
        }
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        val ambiguous = e is IOException || (e is HttpException && (e.code() in 500..599 || e.code() == 409 || e.code() == 408))
        if (!ambiguous && e is HttpException && e.code() in 400..499) onRejected()
        if (!ambiguous || id == null || creator.isBlank()) throw e
        currentCoroutineContext().ensureActive()
        val name = "memos/$id"
        val receipt = try {
            readMemoWithRetry { api.getMemo(MemosUrls.memo(serverBase, name)) }
        } catch (read: HttpException) {
            if (read.code() == 404) throw e
            throw read
        }
        if (receipt.name != name || receipt.creator != creator || receipt.content.orEmpty() != body.content ||
            receipt.visibility != body.visibility || receipt.state != body.state ||
            (receipt.pinned ?: false) != (body.pinned ?: false) || !receipt.attachments.isNullOrEmpty()
        ) throw e
        return receipt
    }
}
