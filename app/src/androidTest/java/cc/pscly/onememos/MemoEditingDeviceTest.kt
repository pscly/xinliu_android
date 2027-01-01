package cc.pscly.onememos

import android.content.Intent
import android.view.WindowManager
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cc.pscly.onememos.core.database.OneMemosDatabase
import cc.pscly.onememos.core.database.entity.MemoEntity
import cc.pscly.onememos.core.database.entity.MemoLocalVersionEntity
import cc.pscly.onememos.data.settings.EncryptedTokenStorage
import cc.pscly.onememos.domain.model.MemoServerState
import cc.pscly.onememos.domain.model.MemoVisibility
import cc.pscly.onememos.domain.model.SyncStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** 仅用于完成引导、未绑定账号的内测包。每次生成唯一测试数据，清理也只按该标识进行。 */
class MemoEditingDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = UUID.randomUUID().toString()
    private lateinit var db: OneMemosDatabase

    @Before fun open() {
        check(context.packageName == "cc.pscly.onememos.dev")
        check(EncryptedTokenStorage(context).getToken().isBlank()) { "拒绝在已登录的内测包写入测试数据" }
        db = Room.databaseBuilder(context, OneMemosDatabase::class.java, "one_memos.db")
            .addMigrations(OneMemosDatabase.MIGRATION_12_13)
            .build()
    }

    @After fun close() {
        if (::db.isInitialized) db.close()
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(12_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun launch(uuid: String? = null, block: (ActivityScenario<MainActivity>) -> Unit) {
        // 部分系统禁止后台测试进程拉起界面，先将内测包带到前台。
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val component = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)?.component)
        device.executeShellCommand("am start -W -n ${component.flattenToShortString()}")
        assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)), 10_000))
        val entry = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (uuid != null) entry.putExtra(MainActivity.EXTRA_START_EDITOR_UUID, uuid)
        ActivityScenario.launch<MainActivity>(entry).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            block(scenario)
        }
    }

    private fun removeLocalTestMemo() = runBlocking {
        val dao = db.memoDao()
        dao.observeAllMemos().first().filter { it.memo.serverId == null && id in it.memo.content }.forEach {
            dao.deleteMemo(it.memo.uuid)
            assertNull(dao.getMemo(it.memo.uuid))
        }
    }

    @Test fun saveBackReopenSearchAndDiscard() {
        val first = "真机回归 $id"
        val edited = "$first 改过正文"
        val dao = db.memoDao()
        try {
            launch {
                waitFor(hasContentDescription("新建随笔"))
                compose.onNodeWithContentDescription("新建随笔").performClick()
                waitFor(hasSetTextAction())
                compose.onNodeWithText("保存").assertIsNotEnabled()
                compose.onNode(hasSetTextAction()).performTextReplacement(first)
                compose.onNodeWithContentDescription("返回").performClick()
                compose.onNodeWithText("继续写").performClick()
                compose.onNodeWithText("保存").performClick()
                waitFor(hasContentDescription(first, substring = true))
                compose.onNode(hasContentDescription(first, substring = true)).performClick()
                waitFor(hasSetTextAction() and hasText(first, substring = true))
                compose.onNode(hasSetTextAction()).performTextReplacement(edited)
                compose.onNodeWithContentDescription("返回").performClick()
                compose.onNodeWithText("保存并返回").performClick()
                waitFor(hasContentDescription(edited, substring = true))
                compose.onNodeWithContentDescription("搜索").performClick()
                waitFor(hasSetTextAction())
                compose.onNode(hasSetTextAction()).performTextReplacement("没有匹配的记录$id")
                compose.waitUntil(5_000) {
                    compose.onAllNodes(hasContentDescription(edited, substring = true)).fetchSemanticsNodes().isEmpty()
                }
                compose.onNode(hasSetTextAction()).performTextReplacement(id.take(8))
                waitFor(hasContentDescription(edited, substring = true))
                compose.onNodeWithContentDescription("清空").performClick()
                compose.onNodeWithContentDescription("关闭").performClick()
                waitFor(hasContentDescription(edited, substring = true))
                compose.onNode(hasContentDescription(edited, substring = true)).performClick()
                waitFor(hasSetTextAction() and hasText(edited, substring = true))
                compose.onNode(hasSetTextAction()).performTextReplacement("放弃修改 $id")
                compose.onNodeWithContentDescription("返回").performClick()
                compose.onNodeWithText("放弃修改").performClick()
                waitFor(hasContentDescription(edited, substring = true))
            }
            val row = runBlocking { dao.observeAllMemos().first().single { id in it.memo.content }.memo }
            assertEquals(edited, row.content)
            assertEquals(SyncStatus.LOCAL_ONLY, row.syncStatus)
        } finally {
            removeLocalTestMemo()
        }
    }

    @Test fun recreationDuringSaveReturnsToListWithoutDuplicating() {
        val text = "重建回归 $id"
        val dao = db.memoDao()
        try {
            launch { scenario ->
                waitFor(hasContentDescription("新建随笔"))
                compose.onNodeWithContentDescription("新建随笔").performClick()
                waitFor(hasSetTextAction())
                compose.onNode(hasSetTextAction()).performTextReplacement(text)
                compose.onNodeWithText("保存").performClick()
                waitFor(hasContentDescription("已记"))
                scenario.recreate()
                waitFor(hasContentDescription(text, substring = true))
                compose.onNodeWithContentDescription("新建随笔").assertExists()
            }
            assertEquals(1, runBlocking { dao.observeAllMemos().first().count { id in it.memo.content } })
        } finally {
            removeLocalTestMemo()
        }
    }

    @Test fun compareAndRestoreOnlyAfterSave() {
        val dao = db.memoDao()
        val original = "远端内容 $id"
        val previous = "此前版本 $id"
        val memo = MemoEntity(
            uuid = id, serverId = "memos/$id", creator = "users/test", content = original,
            createdAt = 100, updatedAt = 200, serverState = MemoServerState.NORMAL,
            visibility = MemoVisibility.PRIVATE, pinned = false, syncStatus = SyncStatus.SYNCED, lastSyncError = null,
        )
        try {
            runBlocking {
                dao.upsertMemo(memo)
                dao.insertVersion(MemoLocalVersionEntity(memoUuid = id, editedAt = 150, content = previous,
                    relation = "SIMILAR", attachmentsJson = "[]"))
            }
            launch(id) {
                waitFor(hasText("查看本地版本", substring = true))
                compose.onNodeWithText("查看本地版本", substring = true).performClick()
                waitFor(hasText(previous))
                compose.onNodeWithText("载入编辑器").performClick()
                waitFor(hasSetTextAction() and hasText(previous))
                assertEquals(original, runBlocking { dao.getMemoEntity(id)?.content })
                compose.onNodeWithText("保存").performClick()
                compose.waitUntil(5_000) { runBlocking { dao.getMemoEntity(id)?.content == previous } }
            }
            assertEquals(1, runBlocking { dao.localVersions(id).size })
        } finally {
            runBlocking {
                dao.deleteMemo(id)
                assertNull(dao.getMemo(id))
                assertTrue(dao.localVersions(id).isEmpty())
            }
        }
    }
}
