package cc.pscly.onememos.ui.feature.quickcapture.draft

import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val DRAFT_ATTACHMENTS = "quick_capture_draft_attachments"

fun draftAttachmentUri(filesDir: File, attachment: QuickCaptureDraftAttachment): String {
    val name = attachment.fileName
    require(name.isNotBlank() && name != "." && name != ".." && File(name).name == name) { "草稿附件文件名无效" }
    return fileUri(File(File(filesDir, DRAFT_ATTACHMENTS), name))
}

/** 将随笔即将引用的草稿文件持久化。成功后由调用方提交随笔，再清理草稿。 */
suspend fun prepareMemoAttachmentUris(filesDir: File, resourceUris: List<String>): List<String> =
    withContext(Dispatchers.IO) {
        if (resourceUris.isEmpty()) return@withContext resourceUris
        val draftDir = File(filesDir, DRAFT_ATTACHMENTS).canonicalFile
        val sources = resourceUris.map { uri ->
            val file = localFile(uri)
            if (file?.parentFile?.canonicalFile != draftDir) return@map null
            if (file.canonicalFile.parentFile != draftDir || !file.isFile) {
                throw IOException("找不到草稿附件：${file.name}")
            }
            file
        }
        val durableDir = File(filesDir, "shared/quick_capture")
        val copies = mutableMapOf<File, String>()
        resourceUris.mapIndexed { index, uri ->
            val file = sources[index] ?: return@mapIndexed uri
            copies.getOrPut(file) { persistDraftFile(file, durableDir) }
        }
    }

private fun localFile(raw: String): File? {
    if (!raw.startsWith("file:", ignoreCase = true)) return null
    val uri = try {
        URI(raw)
    } catch (_: URISyntaxException) {
        return null
    }
    if (!uri.authority.isNullOrEmpty() || uri.isOpaque) return null
    return uri.path?.let(::File)
}

private fun persistDraftFile(source: File, durableDir: File): String {
    Files.createDirectories(durableDir.toPath())
    val staged = File.createTempFile("attachment-", ".tmp", durableDir)
    try {
        val hash = MessageDigest.getInstance("SHA-256")
        source.inputStream().use { input ->
            DigestOutputStream(staged.outputStream(), hash).use { output -> input.copyTo(output) }
        }
        // 重试复用同一份内容；旧版草稿即使复用文件名，也不会覆盖已保存随笔的附件。
        val digest = hash.digest().joinToString("") { "%02x".format(it) }
        val targetDir = File(durableDir, digest)
        Files.createDirectories(targetDir.toPath())
        val target = File(targetDir, source.name)
        if (!target.isFile) {
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        return fileUri(target)
    } finally {
        staged.delete()
    }
}

private fun fileUri(file: File): String = URI("file", "", file.absolutePath, null).toASCIIString()
