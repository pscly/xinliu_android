package cc.pscly.onememos.core.network

import android.net.Uri

/** 多个地址始终来自同一条附件记录。只有前一个地址无法加载时才尝试下一个。 */
@ConsistentCopyVisibility
data class MemoImageSources internal constructor(val candidates: List<String>)

fun memoImageModel(
    cacheUri: String?,
    localUri: String?,
    serverBase: String?,
    remoteName: String?,
    filename: String?,
    mimeType: String?,
    thumbnail: Boolean,
): Any? {
    val sources = buildList {
        // 列表组合期间只检查格式，不在主线程查磁盘或文件提供方。
        if (!cacheUri.isNullOrBlank() && cacheUri.startsWith("file:", ignoreCase = true) &&
            !Uri.parse(cacheUri).path.isNullOrBlank()
        ) add(cacheUri)
        if (!localUri.isNullOrBlank() && localUri !in this) add(localUri)
        if (!serverBase.isNullOrBlank() && !remoteName.isNullOrBlank() &&
            !filename.isNullOrBlank() && mimeType?.startsWith("image/") == true
        ) add(MemosUrls.attachmentFileUrl(serverBase, remoteName, filename, thumbnail))
    }
    return if (sources.size > 1) MemoImageSources(sources) else sources.firstOrNull()
}
