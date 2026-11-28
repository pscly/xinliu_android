package cc.pscly.onememos.overlay

import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import cc.pscly.onememos.ui.feature.quickcapture.draft.QuickCaptureDraft
import cc.pscly.onememos.ui.feature.quickcapture.draft.QuickCaptureDraftStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuickCaptureOverlayWindowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val store = QuickCaptureDraftStore(context)

    @Test
    fun existingDraft_cancelOverwrite_thenOverwrite_reopenAndRestore() {
        check(context.packageName.endsWith(".dev")) { "仅在内测包执行" }
        check(Settings.canDrawOverlays(context)) { "内测包需要悬浮窗权限" }
        assertFalse("请先保存内测包中的原有草稿", store.hasDraftFile())
        val old = "overlay draft before overwrite"
        val replacement = "x"
        val edited = "xy"
        try {
            val launcher = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)?.component)
            device.executeShellCommand("am start -W -n ${launcher.flattenToShortString()}")
            assertTrue("等待内测包进入前台", device.wait(Until.hasObject(By.pkg(context.packageName)), 10_000))
            runBlocking { store.saveDraft(QuickCaptureDraft(1, 1L, old, emptyList())) }
            openOverlay()
            compose.onNode(hasSetTextAction()).performTextReplacement(replacement)
            compose.onNodeWithText("检测到草稿").assertExists()
            compose.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithText("检测到草稿").assertDoesNotExist()
            assertEquals(old, runBlocking { store.loadDraft() }?.text)

            compose.onNode(hasSetTextAction()).performTextReplacement(replacement)
            compose.onNodeWithText("覆盖").performClick()
            compose.onNodeWithText("检测到草稿").assertDoesNotExist()
            // 立即关闭，覆盖草稿还可能处在防抖等待期。
            compose.onNodeWithText("取消").performClick()
            assertTrue(device.wait(Until.gone(By.pkg(context.packageName).text("续写")), 5_000))
            awaitStoredText(replacement)

            openOverlay()
            openOverlay()
            compose.onNodeWithText("恢复草稿").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasSetTextAction() and hasText(replacement)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasSetTextAction()).assertTextContains(replacement)
            compose.onNode(hasSetTextAction()).performTextReplacement(edited)
            awaitStoredText(edited)
            compose.onNodeWithText("续写").performSemanticsAction(SemanticsActions.OnLongClick)
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithText("取消").performClick()
            assertTrue(device.wait(Until.gone(By.pkg(context.packageName).text("续写")), 5_000))
            awaitStoredText(edited)
        } finally {
            context.stopService(Intent(context, QuickCaptureOverlayService::class.java))
            instrumentation.waitForIdleSync()
            runBlocking { if (store.loadDraft()?.text in setOf(old, replacement, edited)) store.clearDraft() }
        }
    }

    private fun openOverlay() {
        context.startActivity(
            Intent(context, QuickCaptureOverlayEntryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        awaitText("续写")
    }

    private fun awaitText(text: String): UiObject2 = await(By.pkg(context.packageName).text(text))

    private fun await(selector: BySelector): UiObject2 =
        requireNotNull(device.wait(Until.findObject(selector), 5_000)) { "找不到控件 $selector" }

    private fun awaitStoredText(expected: String) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (runBlocking { store.loadDraft() }?.text == expected) return
            SystemClock.sleep(50)
        }
        assertEquals(expected, runBlocking { store.loadDraft() }?.text)
    }
}
