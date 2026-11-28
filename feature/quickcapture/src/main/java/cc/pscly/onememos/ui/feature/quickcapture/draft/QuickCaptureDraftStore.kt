package cc.pscly.onememos.ui.feature.quickcapture.draft

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.random.Random

class QuickCaptureDraftStore(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val atomicWriter: DraftAtomicWriter = DraftAtomicWriter { target, bytes ->
        defaultAtomicWrite(target = target, bytes = bytes)
    },
) {
    private val draftDir: File = File(context.noBackupFilesDir, DRAFT_DIR_NAME)
    private val draftFile: File = File(draftDir, DRAFT_FILE_NAME)
    private val draftTmpFile: File = File(draftDir, "$DRAFT_FILE_NAME.tmp")
    // 兼容历史 AtomicFile 落盘（AtomicFile 会生成 draft.json.bak）。
    private val draftLegacyBakFile: File = File(draftDir, "$DRAFT_FILE_NAME.bak")
    private val attachmentsDir: File = File(context.filesDir, ATTACHMENTS_DIR_NAME)

    private val draftFiles = listOf(draftFile, draftTmpFile, draftLegacyBakFile)

    /** 打开记录窗口时同时保护上次被中断的写入和旧版备份。 */
    fun hasDraftFile(): Boolean = draftFile.isFile || draftTmpFile.isFile || draftLegacyBakFile.isFile

    suspend fun loadDraft(): QuickCaptureDraft? =
        withContext(ioDispatcher) {
            // 避免“主线程持锁 + withContext(IO)”导致的恢复/释放锁依赖主线程，从而在 runBlocking 场景死锁。
            mutex.withLock {
                // 读取顺序：draft.json -> draft.json.tmp（上次写入中断残留）-> draft.json.bak（旧 AtomicFile 备份）
                for (f in draftFiles) {
                    val (raw, draft) = readDraftFile(f) ?: continue

                    // 若从 tmp/bak 恢复，顺手迁移到正式 draft.json，避免后续 banner/恢复逻辑出现“文件存在但不可读”。
                    if (f != draftFile) {
                        val migrated = runCatching {
                            if (f == draftTmpFile) {
                                replaceFile(draftTmpFile, draftFile)
                            } else {
                                atomicWriter.write(target = draftFile, bytes = raw.toByteArray(Charsets.UTF_8))
                            }
                        }.isSuccess
                        if (migrated) {
                            draftTmpFile.delete()
                            draftLegacyBakFile.delete()
                        }
                    }
                    return@withLock draft
                }
                return@withLock null
            }
        }

    suspend fun saveDraft(draft: QuickCaptureDraft) {
        withContext(ioDispatcher) {
            mutex.withLock {
                draftDir.mkdirs()
                attachmentsDir.mkdirs()

                val previous = persistedAttachments()
                val normalized =
                    draft.copy(
                        schemaVersion = SCHEMA_VERSION,
                        updatedAt = draft.updatedAt.takeIf { it > 0L } ?: nowProvider(),
                        attachments = draft.attachments.filter { it.fileName.isNotBlank() },
                    )
                val json = encodeDraft(draft = normalized)
                atomicWriter.write(target = draftFile, bytes = json.toByteArray(Charsets.UTF_8))

                // 成功写入后，清理由旧实现/失败写入残留的临时文件。
                runCatching { draftTmpFile.delete() }
                runCatching { draftLegacyBakFile.delete() }

                removeReplacedAttachments(previous, normalized.attachments)
            }
        }
    }

    /** 空文本的自动保存只处理上一份草稿，保留正在导入、尚未写入清单的附件。 */
    suspend fun clearPersistedDraft() {
        withContext(ioDispatcher) {
            mutex.withLock {
                val previous = persistedAttachments()
                for (file in draftFiles.asReversed()) Files.deleteIfExists(file.toPath())
                removeReplacedAttachments(previous, emptyList())
            }
        }
    }

    suspend fun clearDraft() {
        withContext(ioDispatcher) {
            mutex.withLock {
                runCatching { draftFile.delete() }
                runCatching { draftTmpFile.delete() }
                runCatching { draftLegacyBakFile.delete() }
                runCatching { attachmentsDir.deleteRecursively() }
                Unit
            }
        }
    }

    suspend fun copyInAttachment(uri: Uri): QuickCaptureDraftAttachment =
        withContext(ioDispatcher) {
            mutex.withLock {
                attachmentsDir.mkdirs()
                val resolver = context.contentResolver

                val guessedName =
                    runCatching {
                        resolver.query(uri, null, null, null, null)?.use { cursor ->
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                        }
                    }.getOrNull()

                val safeBase =
                    sanitizeFilename(
                        (guessedName ?: "attachment_${nowProvider()}")
                            .trim()
                            .ifBlank { "attachment_${nowProvider()}" },
                    )
                        .take(120)
                        .ifBlank { "attachment_${nowProvider()}" }

                val hasSuffix = safeBase.contains('.') && safeBase.substringAfterLast('.', missingDelimiterValue = "").isNotBlank()
                val suffix =
                    if (hasSuffix) {
                        safeBase.substringAfterLast('.').lowercase(Locale.US)
                    } else {
                        val mime = runCatching { resolver.getType(uri) }.getOrNull().orEmpty()
                        MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.lowercase(Locale.US)
                    }

                val random = Random.nextBytes(6).joinToString("") { b -> ((b.toInt() and 0xFF) + 0x100).toString(16).substring(1) }
                val outName =
                    if (!suffix.isNullOrBlank() && !safeBase.lowercase(Locale.US).endsWith(".$suffix")) {
                        "${nowProvider()}_${random}_${safeBase}.$suffix"
                    } else {
                        "${nowProvider()}_${random}_$safeBase"
                    }.take(180)

                val outFile = File(attachmentsDir, outName)

                resolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: throw IllegalStateException("无法打开附件输入流")

                if (!outFile.exists() || outFile.length() <= 0L) {
                    runCatching { outFile.delete() }
                    throw IllegalStateException("附件拷贝失败")
                }

                QuickCaptureDraftAttachment(
                    fileName = outFile.name,
                    originalName = guessedName?.take(200),
                )
            }
        }

    private fun readDraftFile(file: File): Pair<String, QuickCaptureDraft>? {
        if (!file.isFile) return null
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            raw to decodeDraft(raw)
        }.getOrNull()
    }

    private fun persistedAttachments(): List<QuickCaptureDraftAttachment> =
        draftFiles.firstNotNullOfOrNull { readDraftFile(it)?.second }?.attachments.orEmpty()

    private fun removeReplacedAttachments(
        previous: List<QuickCaptureDraftAttachment>,
        keep: List<QuickCaptureDraftAttachment>,
    ) {
        val removed = previous.mapTo(mutableSetOf()) { it.fileName }
        keep.forEach { removed.remove(it.fileName) }
        // 只删除上一版明确拥有的文件。选择多张图片时，目录中可能还有尚未发布的下一批。
        for (name in removed) {
            if (File(name).name != name) continue
            val file = File(attachmentsDir, name)
            if (file.isFile) file.delete()
        }
    }

    private fun encodeDraft(draft: QuickCaptureDraft): String {
        val obj =
            JSONObject().apply {
                put("schemaVersion", draft.schemaVersion)
                put("updatedAt", draft.updatedAt)
                put("text", draft.text)
                val arr = JSONArray()
                draft.attachments.forEach { att ->
                    arr.put(
                        JSONObject().apply {
                            put("fileName", att.fileName)
                            if (!att.originalName.isNullOrBlank()) put("originalName", att.originalName)
                        },
                    )
                }
                put("attachments", arr)
            }
        return obj.toString()
    }

    private fun decodeDraft(json: String): QuickCaptureDraft {
        val obj = JSONObject(json)
        val schema = obj.optInt("schemaVersion", SCHEMA_VERSION)
        val updatedAt = obj.optLong("updatedAt", 0L)
        val text = obj.optString("text", "")

        val attachments = ArrayList<QuickCaptureDraftAttachment>()
        val arr = obj.optJSONArray("attachments")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val fileName = item.optString("fileName", "").trim()
                if (fileName.isBlank()) continue
                val originalName = item.optString("originalName", "").trim().ifBlank { null }
                val f = File(attachmentsDir, fileName)
                if (!f.exists() || !f.isFile) continue
                attachments += QuickCaptureDraftAttachment(fileName = fileName, originalName = originalName)
            }
        }
        return QuickCaptureDraft(
            schemaVersion = schema,
            updatedAt = updatedAt,
            text = text,
            attachments = attachments,
        )
    }

    private fun sanitizeFilename(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        return buildString(trimmed.length) {
            for (ch in trimmed) {
                when {
                    ch.isLetterOrDigit() -> append(ch)
                    ch == '.' || ch == '_' || ch == '-' -> append(ch)
                    else -> append('_')
                }
            }
        }
            .replace(Regex("_+"), "_")
            .trim('_')
    }

    private companion object {
        // 独立记录页和悬浮窗可以同时持有 Store，两者使用同一个临时文件。
        private val mutex = Mutex()
        private const val SCHEMA_VERSION = 1

        private const val DRAFT_DIR_NAME = "quick_capture_draft"
        private const val DRAFT_FILE_NAME = "draft.json"
        private const val ATTACHMENTS_DIR_NAME = "quick_capture_draft_attachments"

        private fun defaultAtomicWrite(
            target: File,
            bytes: ByteArray,
        ) {
            target.parentFile?.mkdirs()
            // 原子写：同目录写 draft.json.tmp，再 rename 覆盖 draft.json。
            val tmp = File(target.parentFile, "${target.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                runCatching { out.fd.sync() }
            }
            replaceFile(tmp, target)
        }

        private fun replaceFile(tmp: File, target: File) {
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                // 极少数文件系统可能不支持 ATOMIC_MOVE；仍保证“同目录替换 + REPLACE_EXISTING”。
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}

fun interface DraftAtomicWriter {
    fun write(
        target: File,
        bytes: ByteArray,
    )
}
