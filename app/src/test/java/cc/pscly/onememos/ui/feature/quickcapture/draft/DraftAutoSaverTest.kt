package cc.pscly.onememos.ui.feature.quickcapture.draft

import android.app.Application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class DraftAutoSaverTest {
    @Test
    fun restoringASavedDraftCancelsOldDebounceAndRetainsAttachmentsOnTheNextEdit() =
        runTest {
            val writes = mutableListOf<Pair<String, List<QuickCaptureDraftAttachment>>>()
            val saver = DraftAutoSaver(backgroundScope, ioDispatcher = StandardTestDispatcher(testScheduler)) { text, files ->
                writes += text to files
            }
            val photos = listOf(QuickCaptureDraftAttachment("photo.jpg"))
            saver.onTextChanged("待替换")
            saver.seedSaved("恢复的草稿", photos)
            advanceTimeBy(2_000)
            saver.flushNow()
            assertTrue(writes.isEmpty())

            saver.onTextChanged("继续编辑")
            saver.flushNow()
            assertEquals(listOf("继续编辑" to photos), writes)
        }

    @Test
    fun explicitClearWaitsForInFlightWritesAndPreservesSubsequentInput() =
        runTest {
            val events = mutableListOf<String>()
            val releaseOldWrite = CompletableDeferred<Unit>()
            val saver = DraftAutoSaver(backgroundScope, ioDispatcher = StandardTestDispatcher(testScheduler)) { text, files ->
                if (text == "旧稿") releaseOldWrite.await()
                events += text + files.joinToString { it.fileName }
            }
            saver.onTextChanged("旧稿")
            saver.onAttachmentsChanged(listOf(QuickCaptureDraftAttachment("旧图")))
            runCurrent()
            val clear = launch(start = CoroutineStart.UNDISPATCHED) {
                saver.clearSavedDraft { events += "清空" }
            }
            saver.onTextChanged("新稿")
            val flush = launch { saver.flushNow() }
            runCurrent()
            assertTrue(events.isEmpty())

            releaseOldWrite.complete(Unit)
            clear.join()
            flush.join()
            saver.flushNow()
            assertEquals(listOf("旧稿旧图", "清空", "新稿"), events)
        }

    @Test
    fun lateDispatchOfClearCannotEraseAnEditThatArrivedAfterIt() =
        runTest {
            val pendingIo = ArrayDeque<Runnable>()
            val io = Executor { pendingIo.addLast(it) }.asCoroutineDispatcher()
            val events = mutableListOf<String>()
            val saver = DraftAutoSaver(backgroundScope, ioDispatcher = io) { text, _ -> events += text }

            val clear = launch(start = CoroutineStart.UNDISPATCHED) {
                saver.clearSavedDraft { events += "清空" }
            }
            saver.onTextChanged("新稿")
            val flush = launch(start = CoroutineStart.UNDISPATCHED) { saver.flushNow() }
            // 故意先调度后来的 flush，再让旧的清空操作拿到 IO 线程。
            pendingIo.removeLast().run()
            assertTrue(events.isEmpty())
            while (pendingIo.isNotEmpty()) pendingIo.removeFirst().run()
            clear.join()
            flush.join()
            assertEquals(listOf("清空", "新稿"), events)
        }

    @Test
    fun failedClearLeavesTheEmptyRevisionRetryable() =
        runTest {
            val writes = mutableListOf<String>()
            val saver = DraftAutoSaver(backgroundScope, ioDispatcher = StandardTestDispatcher(testScheduler)) { text, _ ->
                writes += text
            }
            saver.onTextChanged("待清空")
            val result = runCatching { saver.clearSavedDraft { throw java.io.IOException("清除失败") } }
            assertTrue(result.isFailure)
            saver.flushNow()
            assertEquals(listOf(""), writes)
        }

    @Test
    fun closingAnUntouchedWindowDoesNotWriteOrClearTheSharedDraft() =
        runTest {
            val writes = mutableListOf<String>()
            val saver = DraftAutoSaver(backgroundScope, ioDispatcher = StandardTestDispatcher(testScheduler)) { text, _ -> writes += text }
            saver.onTextChanged("")
            saver.onAttachmentsChanged(emptyList())
            runCurrent()
            saver.flushNow()
            assertTrue(writes.isEmpty())
        }

    @Test
    fun repeatedLifecycleFlushesRetryFailuresAndSkipAnAlreadySavedRevision() =
        runTest {
            val writes = mutableListOf<String>()
            val saver = DraftAutoSaver(backgroundScope, ioDispatcher = StandardTestDispatcher(testScheduler)) { text, _ ->
                writes += text
                if (writes.size == 1) throw java.io.IOException("模拟写入失败")
            }
            saver.onTextChanged("草稿")
            repeat(3) { saver.flushNow() }
            assertEquals(listOf("草稿", "草稿"), writes)
        }

    @Test
    fun overlappingSavesFinishWithTheLatestRevisionAndOnlyOneWritePerRevision() =
        runTest {
            val writes = mutableListOf<String>()
            val releaseFirst = CompletableDeferred<Unit>()
            val saver = DraftAutoSaver(backgroundScope, ioDispatcher = StandardTestDispatcher(testScheduler)) { text, _ ->
                if (text == "旧") releaseFirst.await()
                writes += text
            }
            saver.onTextChanged("旧")
            val first = launch { saver.flushNow() }
            runCurrent()

            saver.onTextChanged("新")
            val second = launch { saver.flushNow() }
            runCurrent()
            releaseFirst.complete(Unit)
            first.join()
            second.join()
            saver.flushNow()
            assertEquals(listOf("旧", "新"), writes)
        }

    @Test
    fun blockingTheUiThreadDuringFlushStillLetsAnIoSaveFinish() {
        val uiExecutor = Executors.newSingleThreadExecutor()
        val uiDispatcher = uiExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + uiDispatcher)
        val writeStarted = CountDownLatch(1)
        val flushStarted = CountDownLatch(1)
        val releaseWrite = CompletableDeferred<Unit>()
        val writes = AtomicInteger()
        try {
            val saver = DraftAutoSaver(scope) { _, _ ->
                writeStarted.countDown()
                releaseWrite.await()
                writes.incrementAndGet()
            }
            saver.onAttachmentsChanged(listOf(QuickCaptureDraftAttachment("图片")))
            assertTrue(writeStarted.await(5, TimeUnit.SECONDS))

            val close = uiExecutor.submit {
                runBlocking {
                    flushStarted.countDown()
                    saver.flushNow()
                }
            }
            assertTrue(flushStarted.await(5, TimeUnit.SECONDS))
            releaseWrite.complete(Unit)
            close.get(5, TimeUnit.SECONDS)
            assertEquals(1, writes.get())
        } finally {
            releaseWrite.complete(Unit)
            scope.cancel()
            uiExecutor.shutdownNow()
            uiDispatcher.close()
        }
    }

    @Test
    fun cancellingAnEditDiscardsPendingWritesAndAllowsTheNextDraft() =
        runTest {
            val writes = mutableListOf<String>()
            val saver = DraftAutoSaver(backgroundScope, ioDispatcher = StandardTestDispatcher(testScheduler)) { text, attachments ->
                writes += text + attachments.joinToString { it.fileName }
            }
            saver.onTextChanged("已取消")
            saver.onAttachmentsChanged(listOf(QuickCaptureDraftAttachment("旧附件")))
            saver.cancel()
            runCurrent()
            saver.flushNow()
            saver.onTextChanged("新草稿")
            saver.flushNow()
            assertEquals(listOf("新草稿"), writes)
        }

    @Test
    fun onTextChanged_debouncesAndSavesLatestText() =
        runTest {
            val saves = ArrayList<String>()
            val saver =
                DraftAutoSaver(
                    scope = backgroundScope,
                    debounceMs = 1_000L,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    save = { text, _ -> saves += text },
                )

            saver.onTextChanged("a")
            advanceTimeBy(500)
            runCurrent()
            saver.onTextChanged("b")

            advanceTimeBy(999)
            runCurrent()
            assertEquals(0, saves.size)

            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf("b"), saves)
        }

    @Test
    fun flushNow_savesImmediatelyAndSuppressesPendingDebounce() =
        runTest {
            val saves = ArrayList<String>()
            val saver =
                DraftAutoSaver(
                    scope = backgroundScope,
                    debounceMs = 1_000L,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    save = { text, _ -> saves += text },
                )

            saver.onTextChanged("x")
            advanceTimeBy(400)
            runCurrent()

            saver.flushNow()
            assertEquals(listOf("x"), saves)

            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(1, saves.size)
        }

    @Test
    fun onAttachmentsChanged_savesImmediatelyAndCancelsPendingDebounce() =
        runTest {
            data class SaveCall(val text: String, val count: Int)

            val calls = ArrayList<SaveCall>()
            val saver =
                DraftAutoSaver(
                    scope = backgroundScope,
                    debounceMs = 1_000L,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    save = { text, attachments -> calls += SaveCall(text = text, count = attachments.size) },
                )

            saver.onTextChanged("t")
            advanceTimeBy(300)
            runCurrent()

            saver.onAttachmentsChanged(listOf(QuickCaptureDraftAttachment(fileName = "a")))
            runCurrent()
            assertEquals(1, calls.size)
            assertEquals("t", calls[0].text)
            assertEquals(1, calls[0].count)

            advanceTimeBy(2_000)
            runCurrent()
            assertTrue(calls.size == 1)
        }
}
