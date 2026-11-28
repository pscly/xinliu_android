package cc.pscly.onememos.ui.feature.quickcapture.draft

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class QuickCaptureDraftStoreTest {
    @Test
    fun concurrentWindowsCannotWriteTheSameTemporaryFileTogether() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val firstStarted = CountDownLatch(1)
            val finishFirst = CountDownLatch(1)
            val secondStarted = CountDownLatch(1)
            val first = QuickCaptureDraftStore(context, atomicWriter = DraftAtomicWriter { target, bytes ->
                firstStarted.countDown()
                check(finishFirst.await(5, TimeUnit.SECONDS))
                target.writeBytes(bytes)
            })
            val second = QuickCaptureDraftStore(context, atomicWriter = DraftAtomicWriter { target, bytes ->
                secondStarted.countDown()
                target.writeBytes(bytes)
            })
            first.clearDraft()
            val old = async(Dispatchers.IO) { first.saveDraft(QuickCaptureDraft(1, 1, "旧", emptyList())) }
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            val latest = async(Dispatchers.IO) { second.saveDraft(QuickCaptureDraft(1, 2, "新", emptyList())) }
            try {
                assertTrue("不同窗口共用同一个草稿文件，需要串行写入", !secondStarted.await(300, TimeUnit.MILLISECONDS))
            } finally {
                finishFirst.countDown()
            }
            old.await()
            latest.await()
            assertEquals("新", second.loadDraft()?.text)
        }

    @Test
    fun saveDraft_atomicWriterThrows_oldDraftStillLoadable() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()

            val okStore = QuickCaptureDraftStore(context)
            okStore.clearDraft()

            val old = QuickCaptureDraft(schemaVersion = 1, updatedAt = 1L, text = "old", attachments = emptyList())
            okStore.saveDraft(old)
            assertEquals("old", okStore.loadDraft()!!.text)

            val failingStore =
                QuickCaptureDraftStore(
                    context = context,
                    atomicWriter = DraftAtomicWriter { target, bytes ->
                        val tmp = File(target.parentFile, "${target.name}.tmp")
                        tmp.outputStream().use { out -> out.write(bytes) }
                        throw RuntimeException("boom")
                    },
                )

            runCatching {
                failingStore.saveDraft(QuickCaptureDraft(schemaVersion = 1, updatedAt = 2L, text = "new", attachments = emptyList()))
            }

            val loaded = okStore.loadDraft()
            assertNotNull(loaded)
            assertEquals("old", loaded!!.text)
            val tmpFile = File(File(context.noBackupFilesDir, "quick_capture_draft"), "draft.json.tmp")
            assertTrue(tmpFile.exists())
        }

    @Test
    fun loadDraft_keepsTheOnlyBackupWhenMigrationCannotWrite() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = QuickCaptureDraftStore(context)
            store.clearDraft()
            store.saveDraft(QuickCaptureDraft(1, 1L, "还在写的草稿", emptyList()))
            val dir = File(context.noBackupFilesDir, "quick_capture_draft")
            val backup = File(dir, "draft.json.bak")
            assertTrue(File(dir, "draft.json").renameTo(backup))
            val failingStore = QuickCaptureDraftStore(context, atomicWriter = DraftAtomicWriter { _, _ ->
                throw java.io.IOException("模拟迁移写入失败")
            })

            assertEquals("还在写的草稿", failingStore.loadDraft()?.text)
            assertTrue(backup.isFile)
            assertEquals("还在写的草稿", store.loadDraft()?.text)
        }

    @Test
    fun loadDraft_corruptJson_returnsNull() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = QuickCaptureDraftStore(context)
            store.clearDraft()

            val draftFile = File(File(context.noBackupFilesDir, "quick_capture_draft"), "draft.json")
            draftFile.parentFile?.mkdirs()
            draftFile.writeText("{not json", Charsets.UTF_8)

            assertNull(store.loadDraft())
        }

    @Test
    fun loadDraft_tmpExistsButCorrupt_ignoredWhenDraftJsonValid() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = QuickCaptureDraftStore(context)
            store.clearDraft()

            store.saveDraft(QuickCaptureDraft(schemaVersion = 1, updatedAt = 1L, text = "ok", attachments = emptyList()))

            val dir = File(context.noBackupFilesDir, "quick_capture_draft")
            val tmpFile = File(dir, "draft.json.tmp")
            tmpFile.parentFile?.mkdirs()
            tmpFile.writeText("{bad json", Charsets.UTF_8)

            assertEquals("ok", store.loadDraft()!!.text)
        }

    @Test
    fun saveDraft_concurrent_doesNotCorruptJson() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = QuickCaptureDraftStore(context, ioDispatcher = Dispatchers.IO)
            store.clearDraft()

            val jobs =
                listOf(
                    async(Dispatchers.Default) {
                        store.saveDraft(QuickCaptureDraft(schemaVersion = 1, updatedAt = 0L, text = "a", attachments = emptyList()))
                    },
                    async(Dispatchers.Default) {
                        store.saveDraft(QuickCaptureDraft(schemaVersion = 1, updatedAt = 0L, text = "b", attachments = emptyList()))
                    },
                )
            jobs.awaitAll()

            val loaded = store.loadDraft()
            assertNotNull(loaded)
            assertTrue(loaded!!.schemaVersion == 1)
            assertTrue(loaded.updatedAt > 0L)
            assertTrue(loaded.text == "a" || loaded.text == "b")
        }

    @Test
    fun saveDraft_overwrite_cleansOrphanAttachments() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = QuickCaptureDraftStore(context)
            store.clearDraft()

            val attachmentsDir = File(context.filesDir, "quick_capture_draft_attachments").apply { mkdirs() }
            val keepFile = File(attachmentsDir, "keep.txt").apply { writeText("1", Charsets.UTF_8) }
            val orphanFile = File(attachmentsDir, "orphan.txt").apply { writeText("2", Charsets.UTF_8) }

            store.saveDraft(
                QuickCaptureDraft(
                    schemaVersion = 1,
                    updatedAt = 1L,
                    text = "v1",
                    attachments =
                        listOf(
                            QuickCaptureDraftAttachment(fileName = keepFile.name),
                            QuickCaptureDraftAttachment(fileName = orphanFile.name),
                        ),
                ),
            )

            store.saveDraft(
                QuickCaptureDraft(
                    schemaVersion = 1,
                    updatedAt = 2L,
                    text = "v2",
                    attachments = listOf(QuickCaptureDraftAttachment(fileName = keepFile.name)),
                ),
            )

            assertTrue(keepFile.exists())
            assertTrue(!orphanFile.exists())
        }

    @Test
    fun textSnapshotKeepsNewlyImportedAttachment() = checkImportDuringSnapshot { store, _, old ->
        store.saveDraft(old.copy(text = "后到的文本快照"))
    }

    @Test
    fun emptySnapshotKeepsNewlyImportedAttachment() = checkImportDuringSnapshot { store, _, _ ->
        store.clearPersistedDraft()
        assertNull(store.loadDraft())
    }

    @Test
    fun backupRecoveryKeepsNewlyImportedAttachment() = checkImportDuringSnapshot { store, context, old ->
        val dir = File(context.noBackupFilesDir, "quick_capture_draft")
        assertTrue(File(dir, "draft.json").renameTo(File(dir, "draft.json.bak")))
        assertEquals(old, store.loadDraft())
    }

    private fun checkImportDuringSnapshot(
        interveningWrite: suspend (QuickCaptureDraftStore, Context, QuickCaptureDraft) -> Unit,
    ) = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = QuickCaptureDraftStore(context)
        store.clearDraft()
        val draftDir = File(context.filesDir, "quick_capture_draft_attachments").apply { mkdirs() }
        val oldFile = File(draftDir, "previous.png").apply { writeText("旧图") }
        val old = QuickCaptureDraft(1, 1L, "旧正文", listOf(QuickCaptureDraftAttachment(oldFile.name)))
        store.saveDraft(old)
        val incoming = File(context.cacheDir, "incoming.png").apply { writeText("图片内容") }
        val attachment = store.copyInAttachment(Uri.fromFile(incoming))

        interveningWrite(store, context, old)
        val updated = old.copy(attachments = listOf(attachment))
        store.saveDraft(updated)

        assertEquals(updated, store.loadDraft())
        assertEquals("图片内容", File(draftDir, attachment.fileName).readText())
        assertTrue("已从清单移除的旧附件应清理", !oldFile.exists())
    }

    @Test
    fun clearDraft_deletesJsonAndAttachmentsDir() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = QuickCaptureDraftStore(context)
            store.clearDraft()

            val attachmentsDir = File(context.filesDir, "quick_capture_draft_attachments").apply { mkdirs() }
            File(attachmentsDir, "a.txt").writeText("x", Charsets.UTF_8)
            store.saveDraft(QuickCaptureDraft(schemaVersion = 1, updatedAt = 1L, text = "x", attachments = emptyList()))

            store.clearDraft()

            val draftFile = File(File(context.noBackupFilesDir, "quick_capture_draft"), "draft.json")
            val tmpFile = File(File(context.noBackupFilesDir, "quick_capture_draft"), "draft.json.tmp")
            val legacyBak = File(File(context.noBackupFilesDir, "quick_capture_draft"), "draft.json.bak")
            assertTrue(!draftFile.exists())
            assertTrue(!tmpFile.exists())
            assertTrue(!legacyBak.exists())
            assertTrue(!attachmentsDir.exists())
        }

    @Test
    fun copyInAttachment_copiesContentUri_andClearDraftDeletesIt() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = QuickCaptureDraftStore(context)
            store.clearDraft()

            val uri = Uri.parse("content://quickcapture.test/att")
            val shadowResolver = Shadow.extract(context.contentResolver) as ShadowContentResolver
            shadowResolver.registerInputStream(uri, ByteArrayInputStream("hello".toByteArray(Charsets.UTF_8)))

            val att = store.copyInAttachment(uri)
            val outFile = File(File(context.filesDir, "quick_capture_draft_attachments"), att.fileName)
            assertTrue(outFile.exists())
            assertTrue(outFile.length() > 0L)

            store.clearDraft()
            assertTrue(!outFile.exists())
        }
}
