package cc.pscly.onememos.ui.feature.quickcapture.draft

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class DraftAutoSaver(
    private val scope: CoroutineScope,
    private val debounceMs: Long = 1_000L,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val save: suspend (text: String, attachments: List<QuickCaptureDraftAttachment>) -> Unit,
) {
    private val lock = Any()
    private val writeMutex = Mutex()

    private var draft = DraftSnapshot()
    private var savedRevision = draft.revision
    private var pendingTextJob: Job? = null
    private var pendingClear: CompletableDeferred<Unit>? = null

    fun onTextChanged(text: String) {
        synchronized(lock) {
            if (text == draft.text) return
            draft = draft.copy(revision = draft.revision + 1, text = text)
            val revision = draft.revision
            pendingTextJob?.cancel()
            pendingTextJob = scope.launch {
                delay(debounceMs)
                synchronized(lock) {
                    if (revision != draft.revision) return@launch
                    pendingTextJob = null
                }
                persist(revision)
            }
        }
    }

    fun onAttachmentsChanged(attachments: List<QuickCaptureDraftAttachment>) {
        val revision = synchronized(lock) {
            if (attachments == draft.attachments) return
            draft = draft.copy(revision = draft.revision + 1, attachments = attachments.toList())
            pendingTextJob?.cancel()
            pendingTextJob = null
            draft.revision
        }
        scope.launch { persist(revision) }
    }

    suspend fun flushNow() {
        val revision = synchronized(lock) {
            if (savedRevision == draft.revision) return
            pendingTextJob?.cancel()
            pendingTextJob = null
            draft.revision
        }
        persist(revision)
    }

    fun seedSaved(text: String, attachments: List<QuickCaptureDraftAttachment>) {
        synchronized(lock) {
            replaceDraftLocked(text, attachments)
            savedRevision = draft.revision
        }
    }

    fun cancel() = seedSaved("", emptyList())

    suspend fun clearSavedDraft(clear: suspend () -> Unit) {
        val finished = CompletableDeferred<Unit>()
        val previousClear: CompletableDeferred<Unit>?
        val revision: Long
        synchronized(lock) {
            replaceDraftLocked("", emptyList())
            revision = draft.revision
            previousClear = pendingClear
            pendingClear = finished
        }
        // 在切换线程前登记清空操作，后续输入即使先获得 IO 线程，也会等清盘完成再写入。
        withContext(ioDispatcher + NonCancellable) {
            try {
                previousClear?.await()
                writeMutex.withLock {
                    clear()
                    synchronized(lock) {
                        if (draft.revision == revision) savedRevision = revision
                    }
                }
            } finally {
                synchronized(lock) {
                    if (pendingClear === finished) pendingClear = null
                }
                finished.complete(Unit)
            }
        }
    }

    private fun replaceDraftLocked(text: String, attachments: List<QuickCaptureDraftAttachment>) {
        pendingTextJob?.cancel()
        pendingTextJob = null
        draft = DraftSnapshot(revision = draft.revision + 1, text = text, attachments = attachments.toList())
    }

    private suspend fun persist(revision: Long) = withContext(ioDispatcher) {
        // 生命周期收尾可在主线程 runBlocking，磁盘写入与释放互斥锁都必须能在 IO 上完成。
        synchronized(lock) { pendingClear }?.await()
        writeMutex.withLock {
            val snapshot = synchronized(lock) {
                if (revision != draft.revision || revision == savedRevision) return@withLock
                draft
            }
            try {
                save(snapshot.text, snapshot.attachments)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 保留待保存修订，下次 flush 可重试。
                return@withLock
            }
            synchronized(lock) {
                if (revision == draft.revision) savedRevision = revision
            }
        }
    }

    private data class DraftSnapshot(
        val revision: Long = 0L,
        val text: String = "",
        val attachments: List<QuickCaptureDraftAttachment> = emptyList(),
    )
}
