package cc.pscly.onememos.ui.feature.quickcapture.draft

import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftMemoAttachmentsTest {
    @get:Rule val temp = TemporaryFolder()

    private val draftDir get() = File(temp.root, "quick_capture_draft_attachments")

    private fun draftFile(name: String, contents: String): String {
        draftDir.mkdirs()
        File(draftDir, name).writeText(contents)
        return draftAttachmentUri(temp.root, QuickCaptureDraftAttachment(name))
    }

    @Test
    fun mixedUrisKeepOrderAndSurviveClearingDraft() = runBlocking {
        val first = draftFile("一 #.png", "一")
        val second = draftFile("two.jpg", "二")
        val existing = File(temp.root, "existing.jpg").toURI().toString()
        val external = "content://example/picture/12"
        val raw = listOf(external, first, existing, second, first)
        val saved = prepareMemoAttachmentUris(temp.root, raw)
        assertEquals(saved, prepareMemoAttachmentUris(temp.root, raw))
        assertTrue(draftDir.deleteRecursively())
        assertEquals(listOf(external, existing), listOf(saved[0], saved[2]))
        assertEquals(listOf("一", "二", "一"), listOf(1, 3, 4).map { File(URI(saved[it])).readText() })
        assertEquals(saved[1], saved[4])
        assertEquals("一 #.png", File(URI(saved[1])).name)
        assertEquals(saved, prepareMemoAttachmentUris(temp.root, saved))
    }

    @Test
    fun missingAttachmentPreventsCommitAndKeepsDraftForRetry() = runBlocking {
        val good = draftFile("good.txt", "已有附件")
        val missing = draftAttachmentUri(temp.root, QuickCaptureDraftAttachment("later.txt"))
        val uris = listOf(good, missing)
        var committed = false
        val failure = runCatching {
            prepareMemoAttachmentUris(temp.root, uris)
            committed = true
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(committed)
        assertEquals("已有附件", File(URI(good)).readText())
        draftFile("later.txt", "补齐附件")
        val result = prepareMemoAttachmentUris(temp.root, uris)
        assertTrue(draftDir.deleteRecursively())
        assertEquals(listOf("已有附件", "补齐附件"), result.map { File(URI(it)).readText() })
    }

    @Test
    fun reusedLegacyFilenameCannotReplacePreviouslySavedBytes() = runBlocking {
        val uri = draftFile("photo.jpg", "旧图")
        val old = prepareMemoAttachmentUris(temp.root, listOf(uri)).single()
        draftFile("photo.jpg", "新图")
        val new = prepareMemoAttachmentUris(temp.root, listOf(uri)).single()
        assertNotEquals(old, new)
        assertEquals("旧图", File(URI(old)).readText())
        assertEquals("新图", File(URI(new)).readText())
    }

    @Test
    fun siblingFolderAndEmptyListPassThrough() = runBlocking {
        val sibling = File(temp.root, "quick_capture_draft_attachments_old/picture.png").toURI().toString()
        assertEquals(listOf(sibling), prepareMemoAttachmentUris(temp.root, listOf(sibling)))
        assertTrue(prepareMemoAttachmentUris(temp.root, emptyList()).isEmpty())
    }
}
