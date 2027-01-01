package cc.pscly.onememos.worker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import cc.pscly.onememos.core.database.dao.MemoDao
import cc.pscly.onememos.core.database.entity.MemoAttachmentEntity
import cc.pscly.onememos.core.database.entity.MemoEntity
import cc.pscly.onememos.core.database.model.MemoWithAttachments
import cc.pscly.onememos.core.network.MemosApi
import cc.pscly.onememos.core.network.MemosCurrentUserResolver
import cc.pscly.onememos.core.network.MemosUrls
import cc.pscly.onememos.core.network.dto.AttachmentRefDto
import cc.pscly.onememos.core.network.dto.CreateAttachmentRequestDto
import cc.pscly.onememos.core.network.dto.CreateMemoRequestDto
import cc.pscly.onememos.core.network.dto.MemoDto
import cc.pscly.onememos.core.network.dto.SetMemoAttachmentsRequestDto
import cc.pscly.onememos.core.network.dto.UpdateMemoRequestDto
import cc.pscly.onememos.domain.model.FullSyncStatus
import cc.pscly.onememos.domain.model.SyncStatus
import cc.pscly.onememos.domain.repository.CollectionsRepository
import cc.pscly.onememos.domain.repository.SettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.time.Instant
import java.util.UUID
import kotlin.math.max

@HiltWorker
class MemosSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val memoDao: MemoDao,
    private val memosApi: MemosApi,
    private val currentUserResolver: MemosCurrentUserResolver,
    private val settingsRepository: SettingsRepository,
    private val collectionsRepository: CollectionsRepository,
) : CoroutineWorker(appContext, params) {
    private val syncWarnings = mutableListOf<String>()
    private var attachmentUploadMaxBytes: Long = 0L

    // 周期、手动和补跑使用不同任务名。整个拉取与推送串行，避免重复创建同一条随笔。
    override suspend fun doWork(): Result = syncMutex.withLock { runOnce() }

    private suspend fun runOnce(): Result {
        val settings = settingsRepository.settings.first()
        val serverBase = MemosUrls.normalizeServerBase(settings.serverUrl) ?: return Result.success()
        if (settings.token.isBlank()) return Result.success()

        syncWarnings.clear()
        val maxMb = settings.attachmentUploadMaxMb.coerceAtLeast(0)
        attachmentUploadMaxBytes = maxMb * 1024L * 1024L

        val isPeriodic = inputData.getBoolean(KEY_IS_PERIODIC, false)
        val forceFull = inputData.getBoolean(KEY_FORCE_FULL_SYNC, false)
        val isFollowup = inputData.getBoolean(KEY_FOLLOWUP_SYNC, false)

        // 周期任务与一次性任务使用不同 unique name，会发生重叠。
        // 规则：fullSync 正在 RUNNING 时，周期任务直接跳过，避免重复进入 full sync/相互踩状态。
        if (isPeriodic && settings.fullSync.status == FullSyncStatus.RUNNING) {
            return Result.success()
        }

        // 周期任务/补跑任务永远不触发 full sync；仅普通一次性任务保留“非 SUCCESS 自动 full sync / forceFull 强制 full sync”。
        val needFull = (!isPeriodic && !isFollowup) && (forceFull || settings.fullSync.status != FullSyncStatus.SUCCESS)
        val fullRunId = if (needFull) UUID.randomUUID().toString() else null
        val fullTracker = FullSyncTracker()

        return try {
            val startedAt = System.currentTimeMillis()
            ensureCurrentUserCreator(serverBase, settings.currentUserCreator, settings.token)

            // 仅在需要全量同步时写入 RUNNING；普通同步不改变 DataStore 状态。
            if (needFull && fullRunId != null) {
                settingsRepository.setFullSyncRunning(fullRunId)
            }

            syncPending(serverBase)
            val afterPending = System.currentTimeMillis()

            if (needFull && fullRunId != null) {
                performFullSync(
                    serverBase = serverBase,
                    runId = fullRunId,
                    tracker = fullTracker,
                    memoDao = memoDao,
                    memosApi = memosApi,
                    initialCreator = settingsRepository.settings.first().currentUserCreator.trim(),
                    ensureActive = ::ensureNotStopped,
                    onCreatorResolved = settingsRepository::setCurrentUserCreator,
                    onProgress = { id, stage, pages, items ->
                        settingsRepository.setFullSyncProgress(
                            runId = id,
                            stage = stage,
                            pagesFetched = pages,
                            itemsFetched = items,
                        )
                    },
                    onSuccess = { id, stage, pages, items ->
                        settingsRepository.setFullSyncSuccess(
                            runId = id,
                            stage = stage,
                            pagesFetched = pages,
                            itemsFetched = items,
                        )
                    },
                )
            } else {
                refreshFromServer(serverBase)
            }
            val afterPull = System.currentTimeMillis()

            // 同步完成后触发一次“离线图片预取”。若用户在设置里关闭，PrefetchWorker 会快速退出。
            enqueuePrefetchWork()

            // requestSync 使用 KEEP，运行中触发的新同步意图会被吞掉；
            // 因此在本轮成功结束时，如果仍有 DIRTY，则补跑一次（最多一次，避免无限循环）。
            maybeEnqueueFollowupSync(isPeriodic = isPeriodic, isFollowup = isFollowup)

            settingsRepository.setLastSyncSuccess()
            persistSyncWarningsAfterSuccessIfAny()
            Log.i(
                TAG_LOG,
                "同步成功: periodic=$isPeriodic full=$needFull " +
                    "上传耗时=${afterPending - startedAt}ms 拉取耗时=${afterPull - afterPending}ms " +
                    "收尾耗时=${System.currentTimeMillis() - afterPull}ms",
            )
            Result.success()
        } catch (e: CancellationException) {
            // 取消由 WorkManager/协程调度触发；必须透传，避免被当成失败后重试。
            if (needFull && fullRunId != null) {
                // 取消也要落盘，避免 UI/后续逻辑一直认为“正在全量同步”。
                // 必须在 NonCancellable 下写入，否则可能在取消传播过程中被中断。
                withContext(NonCancellable) {
                    settingsRepository.setFullSyncCancelled(
                        runId = fullRunId,
                        stage = fullTracker.stage,
                        pagesFetched = fullTracker.pagesFetchedTotal,
                        itemsFetched = fullTracker.itemsFetchedTotal,
                    )
                }
            }
            throw e
        } catch (e: Throwable) {
            when (val decision = WorkerRetryPolicy.classify(err = e, runAttemptCount = runAttemptCount)) {
                is WorkerRetryPolicy.Decision.PropagateCancellation -> throw e
                is WorkerRetryPolicy.Decision.Classified -> {
                    settingsRepository.setLastSyncError(
                        decision.userMessage,
                        httpCode = decision.httpCode,
                    )
                    if (needFull && fullRunId != null) {
                        settingsRepository.setFullSyncFailed(
                            runId = fullRunId,
                            stage = fullTracker.stage,
                            pagesFetched = fullTracker.pagesFetchedTotal,
                            itemsFetched = fullTracker.itemsFetchedTotal,
                            error = decision.userMessage,
                        )
                    }
                    if (decision.retry) Result.retry() else Result.success()
                }
            }
        }
    }

    private suspend fun ensureNotStopped() {
        if (isStopped) throw CancellationException("Worker stopped")
        currentCoroutineContext().ensureActive()
    }

    private suspend fun ensureCurrentUserCreator(serverBase: String, current: String, bearerToken: String) {
        if (current.isNotBlank()) return
        val resolved = resolveCurrentUserCreator(serverBase, bearerToken) ?: return
        settingsRepository.setCurrentUserCreator(resolved)
    }

    private suspend fun persistSyncWarningsAfterSuccessIfAny() {
        if (syncWarnings.isEmpty()) return
        val warningText = syncWarnings.joinToString(separator = "\n").trim().take(2000)
        if (warningText.isNotBlank()) {
            settingsRepository.setLastSyncError(warningText, httpCode = 0)
        }
    }

    private suspend fun resolveCurrentUserCreator(serverBase: String, bearerToken: String): String? {
        return currentUserResolver.resolve(serverBase, bearerToken = bearerToken)
    }

    private fun enqueuePrefetchWork() {
        val constraints =
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

        val request =
            OneTimeWorkRequestBuilder<AttachmentPrefetchWorker>()
                .setConstraints(constraints)
                .addTag(AttachmentPrefetchWorker.TAG)
                .build()

        WorkManager.getInstance(applicationContext).enqueueUniqueWork(
            AttachmentPrefetchWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private suspend fun syncPending(serverBase: String) {
        for (uuid in memoDao.pendingMemoUuids()) {
            ensureNotStopped()
            val current = memoDao.beginSync(uuid) ?: continue
            try {
                syncOne(serverBase, current)
            } catch (e: CancellationException) {
                withContext(NonCancellable) { memoDao.finishSync(uuid, SyncStatus.DIRTY, null) }
                throw e
            } catch (e: Exception) {
                val decision = WorkerRetryPolicy.classify(e, runAttemptCount)
                val message = (decision as? WorkerRetryPolicy.Decision.Classified)?.userMessage ?: "同步失败"
                memoDao.finishSync(uuid, SyncStatus.FAILED, message)
                if (e is HttpException || e is java.io.IOException) throw e
                syncWarnings += message
            }
        }
    }

    private suspend fun syncOne(serverBase: String, current: MemoWithAttachments) {
        var memo = current.memo
        val originalId = memo.serverId?.takeIf { it.isNotBlank() }
        var remote: MemoDto? = null
        var create = originalId == null
        if (originalId != null) {
            // 读取超时、鉴权失败等不能当成“没有远端改动”继续覆盖。
            remote = try {
                memosApi.getMemo(url = MemosUrls.memo(serverBase, originalId))
            } catch (e: HttpException) {
                if (e.code() != 404) throw e
                null
            }
            if (!isSending(memo)) return
            if (remote != null) {
                check(remote.name == originalId) { "返回的记录与请求不一致" }
                val updated = parseEpochMillis(remote.updateTime) ?: parseEpochMillis(remote.displayTime)
                    ?: parseEpochMillis(remote.createTime)
                if (updated != null && updated > memo.updatedAt) {
                    // 保留一条时间线记录。仅有本地差异时保存可恢复历史，和接受远端在同一事务完成。
                    val applied = memoDao.applyRemoteIfCurrent(
                        expected = memo,
                        remote = remote.toMemoEntity(existing = memo),
                        attachments = remote.toAttachmentEntities(memo.uuid, current.attachments),
                        version = localVersionIfNeeded(current, remote),
                    )
                    if (!applied) memoDao.finishSync(memo.uuid, SyncStatus.DIRTY, null)
                    return
                }
            }

            // 服务端已有同一正文和属性，无须 PATCH 刷新时间戳；置顶、可见性及归档变更仍需写入。
            if (remote == null || remote.content.orEmpty() != memo.content ||
                remote.visibility != memo.visibility.name || remote.state != memo.serverState.name ||
                (remote.pinned ?: false) != memo.pinned
            ) {
                try {
                    updateMemoOnServer(serverBase, memo)
                } catch (e: HttpException) {
                    if (!shouldRecreateAfterPatchError(e.code())) throw e
                    create = true
                }
            }
        }

        if (create) {
            if (!isSending(memo)) return
            val created = createMemoOnServer(serverBase, memo.copy(serverId = null))
            val name = created.name?.takeIf { it.isNotBlank() } ?: error("服务端未返回记录编号")
            val creator = created.creator?.trim()?.takeIf { it.isNotBlank() }
            // 服务器已提交，即使此时被取消也应先绑定标识，防止下一轮再次创建。
            val bound = withContext(NonCancellable) {
                memoDao.bindServerId(memo.uuid, memo.serverId, name, creator)
            }
            if (bound == 0) return
            memo = memo.applyRecreatedServerId(name, creator)
            if (creator != null && settingsRepository.settings.first().currentUserCreator.isBlank()) {
                settingsRepository.setCurrentUserCreator(creator)
            }
            try {
                collectionsRepository.backfillMemoRefId(memoUuid = memo.uuid, memoServerId = name)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                syncWarnings += "随笔已保存，锦囊关联待更新"
            }
            remote = created
        }

        val serverId = checkNotNull(memo.serverId)
        if (!isSending(memo)) return
        val ordered = current.attachments.sortedWith(
            compareBy<MemoAttachmentEntity> { it.sortOrder }.thenBy { it.createdAt }.thenBy { it.id },
        )
        val uploaded = uploadAttachmentsIfNeeded(serverBase, memo, ordered)
        val names = uploaded.mapNotNull { it.remoteName }.distinct()
        val serverNames = remote?.attachments.orEmpty().mapNotNull { it.name }
        if (names != serverNames) {
            if (!isSending(memo)) return
            memosApi.setMemoAttachments(
                url = MemosUrls.memoAttachments(serverBase, serverId),
                body = SetMemoAttachmentsRequestDto(
                    name = serverId,
                    attachments = names.map { AttachmentRefDto(name = it) },
                ),
            )
        }
        if (uploaded.any { !it.localUri.isNullOrBlank() && it.remoteName.isNullOrBlank() }) {
            // 跳过的附件不可标成已同步，否则本轮回拉会将其从本机抹掉。
            memoDao.finishSync(memo.uuid, SyncStatus.FAILED, "有本地附件未上传，请检查文件和大小限制后重试")
            return
        }
        // 只确认仍在发送的快照。已变成 DIRTY 的记录留给下一轮，不覆盖新正文。
        memoDao.finishSync(memo.uuid, SyncStatus.SYNCED, null)
    }

    private suspend fun isSending(memo: MemoEntity): Boolean =
        memoDao.getMemoEntity(memo.uuid)?.let {
            it.syncStatus == SyncStatus.SYNCING && it.serverId == memo.serverId &&
                it.content == memo.content && it.updatedAt == memo.updatedAt
        } == true

    private suspend fun maybeEnqueueFollowupSync(isPeriodic: Boolean, isFollowup: Boolean) {
        if (isPeriodic || isFollowup) return

        if (!memoDao.hasDirtyMemo()) return

        val constraints =
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

        val request =
            OneTimeWorkRequestBuilder<MemosSyncWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_FOLLOWUP_SYNC to true))
                // Android 14 更容易冻结后台进程：能拿到 quota 时尽快执行；拿不到则自动降级为普通任务
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag(TAG)
                .build()

        // 优先 append 到当前 unique work 链末尾，避免 REPLACE 造成自取消；
        // 若 WorkManager 版本不支持 APPEND，则退化为独立 unique name（只保证“不自取消”）。
        val append = runCatching { ExistingWorkPolicy.valueOf("APPEND") }.getOrNull()
        if (append != null) {
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                append,
                request,
            )
        } else {
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                UNIQUE_FOLLOWUP_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }

    private suspend fun createMemoOnServer(
        serverBase: String,
        memo: MemoEntity,
    ): MemoDto {
        val location = memo.locationDtoOrNull()
        val request =
            CreateMemoRequestDto(
                state = memo.serverState.name,
                content = memo.content,
                visibility = memo.visibility.name,
                pinned = memo.pinned,
                location = location,
            )
        val url = MemosUrls.createMemo(serverBase)
        if (location == null) {
            return memosApi.createMemo(url = url, memo = request)
        }
        return try {
            memosApi.createMemo(url = url, memo = request)
        } catch (e: HttpException) {
            // 超时或 5xx 时服务端可能已经创建成功，只有明确的参数拒绝才允许降级重发。
            if (e.code() != 400 && e.code() != 422) throw e
            // 兼容 <0.31 的服务端：protojson 可能因未知字段 location 直接报错。
            // 去掉 location 重试一次，避免“多带一个字段”把整条笔记同步卡死。
            memosApi.createMemo(url = url, memo = request.copy(location = null))
        }
    }

    private suspend fun updateMemoOnServer(
        serverBase: String,
        memo: MemoEntity,
    ) {
        val serverId = memo.serverId ?: return

        val updateMask = listOf("content", "visibility", "pinned", "state").joinToString(",")
        val request =
            UpdateMemoRequestDto(
                name = serverId,
                state = memo.serverState.name,
                content = memo.content,
                visibility = memo.visibility.name,
                pinned = memo.pinned,
            )

        memosApi.updateMemo(
            url = MemosUrls.memo(serverBase, serverId),
            updateMask = updateMask,
            memo = request,
        )
    }

    private suspend fun uploadAttachmentsIfNeeded(
        serverBase: String,
        memo: MemoEntity,
        attachments: List<MemoAttachmentEntity>,
    ): List<MemoAttachmentEntity> {
        val serverId = memo.serverId ?: return attachments

        val maxBytes = attachmentUploadMaxBytes

        val updated = attachments.toMutableList()
        for ((index, attachment) in attachments.withIndex()) {
            if (!attachment.remoteName.isNullOrBlank()) continue
            val localUri = attachment.localUri ?: continue

            val uri = Uri.parse(localUri)
            val originalFilename = attachment.filename ?: resolveFilename(uri) ?: "attachment_${attachment.id}"
            val originalMimeType = resolveMimeType(uri = uri, filename = originalFilename, explicitMime = attachment.mimeType)

            val knownSizeBytes = resolveSizeBytes(uri)
            if (maxBytes > 0 && knownSizeBytes != null && knownSizeBytes > maxBytes) {
                syncWarnings += buildAttachmentOversizeWarning(
                    filename = originalFilename,
                    mimeType = originalMimeType,
                    sizeBytes = knownSizeBytes,
                    maxBytes = maxBytes,
                )
                continue
            }

            val (created, usedFilename, usedMimeType) =
                try {
                    if (!originalMimeType.startsWith("image/")) {
                        val body =
                            StreamingCreateAttachmentRequestBody(
                                filename = originalFilename,
                                type = originalMimeType,
                                memo = serverId,
                                externalLink = null,
                                knownContentSizeBytes = knownSizeBytes,
                                openInputStream = {
                                    val raw = openInputStreamSmart(uri)
                                    val limited =
                                        if (maxBytes > 0 && knownSizeBytes == null) {
                                            LimitCountingInputStream(raw, maxBytes)
                                        } else {
                                            raw
                                        }
                                    LocalReadWrappingInputStream(limited)
                                },
                            )
                        memosApi.createAttachmentRaw(
                            url = MemosUrls.createAttachment(serverBase),
                            body = body,
                        )
                            .let { Triple(it, originalFilename, originalMimeType) }
                    } else {
                        val payload =
                            prepareUploadPayload(
                                uri = uri,
                                filename = originalFilename,
                                mimeType = originalMimeType,
                                maxBytes = maxBytes,
                                knownSizeBytes = knownSizeBytes,
                            )

                        if (maxBytes > 0 && payload.bytes.size.toLong() > maxBytes) {
                            syncWarnings += buildAttachmentOversizeWarning(
                                filename = payload.filename,
                                mimeType = payload.mimeType,
                                sizeBytes = payload.bytes.size.toLong(),
                                maxBytes = maxBytes,
                            )
                            continue
                        }

                        val contentBase64 = Base64.encodeToString(payload.bytes, Base64.NO_WRAP)
                        memosApi.createAttachment(
                            url = MemosUrls.createAttachment(serverBase),
                            attachment =
                                CreateAttachmentRequestDto(
                                    filename = payload.filename,
                                    contentBase64 = contentBase64,
                                    type = payload.mimeType,
                                    memo = serverId,
                                    externalLink = null,
                                ),
                        ).let { Triple(it, payload.filename, payload.mimeType) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: HttpException) {
                    val code = e.code()
                    when {
                        code == 401 || code == 403 -> throw e
                        code in 400..499 -> {
                            syncWarnings += buildAttachmentSkipWarning(
                                filename = originalFilename,
                                mimeType = originalMimeType,
                                sizeBytes = knownSizeBytes,
                                maxBytes = maxBytes,
                                reason = "上传失败（HTTP $code）",
                            )
                            continue
                        }
                        else -> throw e
                    }
                } catch (e: AttachmentOversizeException) {
                    syncWarnings += buildAttachmentOversizeWarning(
                        filename = originalFilename,
                        mimeType = originalMimeType,
                        sizeBytes = e.seenBytes,
                        maxBytes = e.maxBytes,
                    )
                    continue
                } catch (e: SecurityException) {
                    syncWarnings += buildAttachmentSkipWarning(
                        filename = originalFilename,
                        mimeType = originalMimeType,
                        sizeBytes = knownSizeBytes,
                        maxBytes = maxBytes,
                        reason = "无权限读取附件",
                    )
                    continue
                } catch (e: java.io.FileNotFoundException) {
                    syncWarnings += buildAttachmentSkipWarning(
                        filename = originalFilename,
                        mimeType = originalMimeType,
                        sizeBytes = knownSizeBytes,
                        maxBytes = maxBytes,
                        reason = "附件不存在或无法打开",
                    )
                    continue
                } catch (e: LocalReadIOException) {
                    syncWarnings += buildAttachmentSkipWarning(
                        filename = originalFilename,
                        mimeType = originalMimeType,
                        sizeBytes = knownSizeBytes,
                        maxBytes = maxBytes,
                        reason = "附件读取失败",
                    )
                    continue
                }

            val remoteName = created.name ?: throw IllegalStateException("服务端未返回 attachment.name")

            val newEntity =
                attachment.copy(
                    remoteName = remoteName,
                    filename = created.filename ?: usedFilename,
                    mimeType = created.type ?: usedMimeType,
                )
            // 编辑中已移除的附件不能被上传响应重新插回。
            memoDao.bindUploadedAttachment(
                attachment.id, memo.uuid, attachment.localUri, remoteName, newEntity.filename, newEntity.mimeType,
            )
            updated[index] = newEntity
        }
        return updated
    }

    private data class UploadPayload(
        val bytes: ByteArray,
        val filename: String,
        val mimeType: String,
    )

    private fun prepareUploadPayload(
        uri: Uri,
        filename: String,
        mimeType: String,
        maxBytes: Long,
        knownSizeBytes: Long?,
    ): UploadPayload {
        // memos API 需要 base64；为避免大图直接读入内存导致 OOM，这里对图片做“降采样 + 压缩”。
        val isImage = mimeType.startsWith("image/")
        val isGif = mimeType.equals("image/gif", ignoreCase = true)

        if (isImage && !isGif) {
            val compressed = runCatching { compressImage(uri, filename, mimeType) }.getOrNull()
            if (compressed != null) return compressed
        }

        val bytes =
            try {
                val raw = openInputStreamSmart(uri)
                val limited =
                    if (maxBytes > 0 && knownSizeBytes == null) {
                        LimitCountingInputStream(raw, maxBytes)
                    } else {
                        raw
                    }
                LocalReadWrappingInputStream(limited).use { it.readBytes() }
            } catch (e: java.io.IOException) {
                throw if (e is AttachmentOversizeException || e is LocalReadIOException) e else LocalReadIOException(e)
            }
        return UploadPayload(bytes = bytes, filename = filename, mimeType = mimeType)
    }

    private fun compressImage(uri: Uri, filename: String, mimeType: String): UploadPayload? {
        val resolver = applicationContext.contentResolver
        val source =
            if (uri.scheme.equals("file", ignoreCase = true)) {
                val path = uri.path ?: return null
                ImageDecoder.createSource(File(path))
            } else {
                ImageDecoder.createSource(resolver, uri)
            }

        val maxSide = 2048
        val bitmap =
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val longest = max(w, h).coerceAtLeast(1)
                if (longest > maxSide) {
                    val scale = maxSide.toFloat() / longest.toFloat()
                    decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                }
                // 避免占用过多 GPU/硬件位图内存，后台上传更稳
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }

        val usePng = bitmap.hasAlpha() && mimeType.equals("image/png", ignoreCase = true)
        val outFormat = if (usePng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val outMime = if (usePng) "image/png" else "image/jpeg"
        val outFilename = normalizeFilenameForMime(filename, outMime)
        val quality = if (usePng) 100 else 85

        val out = ByteArrayOutputStream()
        val ok = bitmap.compress(outFormat, quality, out)
        if (!ok) return null

        val bytes = out.toByteArray()
        if (bytes.isEmpty()) return null
        return UploadPayload(bytes = bytes, filename = outFilename, mimeType = outMime)
    }

    private fun openInputStreamSmart(uri: Uri): java.io.InputStream {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: throw java.io.FileNotFoundException("无法读取附件：$uri")
            return FileInputStream(File(path))
        }
        return applicationContext.contentResolver.openInputStream(uri)
            ?: throw java.io.FileNotFoundException("无法读取附件：$uri")
    }

    private fun normalizeFilenameForMime(filename: String, mimeType: String): String {
        val base = filename.substringBeforeLast('.', missingDelimiterValue = filename).ifBlank { "image" }
        return when (mimeType.lowercase()) {
            "image/jpeg" -> "$base.jpg"
            "image/png" -> "$base.png"
            else -> filename
        }
    }

    private fun resolveFilename(uri: Uri): String? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: return null
            return runCatching { File(path).name }.getOrNull()
        }
        return try {
            applicationContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveMimeType(uri: Uri, filename: String, explicitMime: String?): String {
        if (!explicitMime.isNullOrBlank()) return explicitMime

        val resolverType = runCatching { applicationContext.contentResolver.getType(uri) }.getOrNull()
        if (!resolverType.isNullOrBlank()) return resolverType

        val ext = filename.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        if (ext.isNotBlank()) {
            val guessed = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            if (!guessed.isNullOrBlank()) return guessed
        }

        return "application/octet-stream"
    }

    private fun resolveSizeBytes(uri: Uri): Long? {
        return resolveAttachmentSizeBytes(applicationContext, uri)
    }

    private fun buildAttachmentOversizeWarning(
        filename: String,
        mimeType: String,
        sizeBytes: Long,
        maxBytes: Long,
    ): String {
        return buildAttachmentSkipWarning(
            filename = filename,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            maxBytes = maxBytes,
            reason = "附件大小超限，已跳过",
        )
    }

    private fun buildAttachmentSkipWarning(
        filename: String,
        mimeType: String,
        sizeBytes: Long?,
        maxBytes: Long,
        reason: String,
    ): String {
        val safeName = filename.trim().take(120)
        val sizePart = if (sizeBytes != null) "${sizeBytes}B" else "未知"
        val maxPart = if (maxBytes > 0) "${maxBytes}B" else "不限制"
        return "$reason：$safeName（$mimeType，大小 $sizePart，上限 $maxPart）"
    }

    private fun parseEpochMillis(raw: String?): Long? =
        runCatching { if (raw.isNullOrBlank()) null else Instant.parse(raw).toEpochMilli() }.getOrNull()

    /**
     * 增量拉取：按 `update_time desc` 逐页拉取并落库。
     *
     * 性能约束（1.17.5）：
     * - 与本地完全一致的记录直接跳过（见 [upsertRemoteMemoFromDtoIfSafe] 返回值），
     *   不跑 Markdown 派生、不写库；
     * - 列表按更新时间倒序，**某一页没有任何变化时，更旧的页也不会变化**，直接停止翻页。
     *   常规同步（无远端改动）从 4 页 × 50 条降到 1 页。
     */
    private suspend fun refreshFromServer(serverBase: String) {
        val startedAt = System.currentTimeMillis()
        var pageToken: String? = null
        var orderBy: String? = RECENT_MEMOS_ORDER_BY
        var pages = 0
        var changedTotal = 0
        val creatorState = CreatorState(currentCreator = settingsRepository.settings.first().currentUserCreator.trim())
        while (pages < 4) { // 最多拉 4 页（约 200 条），避免首次就拉爆
            val page =
                listRecentMemosPage(
                    memosApi = memosApi,
                    url = MemosUrls.listMemos(serverBase),
                    pageToken = pageToken,
                    orderBy = orderBy,
                )
            val response = page.response
            orderBy = page.orderBy

            var changedInPage = 0
            for (dto in response.memos) {
                val changed =
                    upsertRemoteMemoFromDtoIfSafe(
                        dto = dto,
                        memoDao = memoDao,
                        creatorState = creatorState,
                        onCreatorResolved = settingsRepository::setCurrentUserCreator,
                    )
                if (changed) changedInPage += 1
            }
            changedTotal += changedInPage
            pages += 1

            pageToken = response.nextPageToken
            if (pageToken.isNullOrBlank()) break
            // 仅当服务端确实采用“按更新时间倒序”时，才能用“本页无变化”推断后续页无变化。
            // （老服务端可能拒绝该 orderBy 并回退默认排序，此时必须继续翻页以免漏掉改动。）
            val sortedByUpdateTime = page.orderBy == RECENT_MEMOS_ORDER_BY
            if (sortedByUpdateTime && changedInPage == 0) break
        }
        Log.i(
            TAG_LOG,
            "refreshFromServer 完成: pages=$pages changed=$changedTotal 耗时=${System.currentTimeMillis() - startedAt}ms",
        )
    }

    companion object {
        private val syncMutex = Mutex()
        const val UNIQUE_WORK_NAME = "one_memos_sync"
        const val TAG = "one_memos_sync"
        const val FULL_RESYNC_TAG = "one_memos_sync_full_resync"

        /** 同步耗时/进度日志 tag：`adb logcat -s MemoSync` 可直接看各阶段耗时。 */
        const val TAG_LOG = "MemoSync"

        /**
         * 周期同步专用标记 tag。
         *
         * 用途：周期任务复用本 Worker 类，WorkManager 会自动带上类名 tag，
         * 因此仅靠 [TAG] 无法区分“一次性同步”与“周期同步”。此标记用于把周期任务
         * 从“同步中”状态里排除（见 WorkManagerSyncStatusMonitor）。
         */
        const val PERIODIC_MARKER_TAG = "one_memos_sync_periodic_marker"

        private const val UNIQUE_FOLLOWUP_WORK_NAME = "one_memos_sync_followup"

        // WorkManager inputData: 是否强制触发全量同步。
        const val KEY_FORCE_FULL_SYNC = "force_full_sync"

        // WorkManager inputData: 是否为周期同步（周期任务不触发 full sync）。
        const val KEY_IS_PERIODIC = "is_periodic"

        // WorkManager inputData: 是否为补跑同步（补跑只做轻量同步，不再触发 full sync，且避免无限补跑）。
        const val KEY_FOLLOWUP_SYNC = "followup_sync"
    }
}

/**
 * PATCH 更新失败时，是否应当按“新建”重新上传。
 *
 * 只有 404 表示“远端已不存在”（网页端删除 / 本地残留的冲突副本）；
 * 401/403/5xx/网络错误必须原样抛出，否则会把“无权限/服务器故障”误判成“已删除”，
 * 从而重复创建脏数据。
 */
internal fun shouldRecreateAfterPatchError(httpCode: Int): Boolean = httpCode == 404
/**
 * 远端 404 后重新创建成功时，把新的 serverId 应用到本地实体。
 *
 * 注意：必须保留原 uuid（本地业务主键不变），只替换 serverId；
 * creator 由服务端返回值优先，缺省时保留本地值。
 */
internal fun MemoEntity.applyRecreatedServerId(
    newServerId: String,
    newCreator: String?,
): MemoEntity = copy(serverId = newServerId, creator = newCreator?.takeIf { it.isNotBlank() } ?: creator)
