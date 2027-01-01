package cc.pscly.onememos

import cc.pscly.onememos.core.network.MemoImageSources
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 保留原请求的尺寸、解码和缓存配置。滚动离屏取消时不再尝试其他地址。 */
internal class MemoImageFallback : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val sources = request.data as? MemoImageSources ?: return chain.proceed(request)
        for ((index, candidate) in sources.candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val result = chain.proceed(request.newBuilder().data(candidate).build())
            if (result !is ErrorResult || index == sources.candidates.lastIndex) return result
        }
        error("缺少图片地址")
    }
}
