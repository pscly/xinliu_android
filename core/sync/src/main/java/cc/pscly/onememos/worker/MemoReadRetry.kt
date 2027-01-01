package cc.pscly.onememos.worker

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import retrofit2.HttpException
import java.net.SocketException
import java.net.SocketTimeoutException

/** 只在读取同一记录或同一页时使用。短暂超时、连接中断或网关错误最多重读一次，其他错误交还同步策略。 */
internal suspend fun <T> readMemoWithRetry(read: suspend () -> T): T {
    try {
        return read()
    } catch (error: Exception) {
        if (error !is SocketTimeoutException && error !is SocketException &&
            !(error is HttpException && error.code() in 502..504)
        ) throw error
        currentCoroutineContext().ensureActive()
        delay(400)
        return read()
    }
}
