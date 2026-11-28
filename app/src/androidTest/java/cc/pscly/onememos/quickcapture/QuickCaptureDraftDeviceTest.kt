package cc.pscly.onememos.quickcapture

import android.content.Intent
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cc.pscly.onememos.ui.feature.quickcapture.QuickCaptureActivity
import cc.pscly.onememos.ui.feature.quickcapture.draft.QuickCaptureDraftStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class QuickCaptureDraftDeviceTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun closingAndReopeningRestoresTheLatestEdit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = QuickCaptureDraftStore(context)
        check(context.packageName.endsWith(".dev")) { "仅在内测包执行" }
        assumeTrue("保留设备上的已有草稿", !store.hasDraftFile())
        val first = "真机回归·第一句"
        val second = "$first，接着写"
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val launcher = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)?.component)
        device.executeShellCommand("am start -W -n ${launcher.flattenToShortString()}")
        assertTrue("等待内测包进入前台", device.wait(Until.hasObject(By.pkg(context.packageName)), 10_000))
        val entry = Intent(context, QuickCaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ActivityScenario.launch<QuickCaptureActivity>(entry).use {
                compose.onNode(hasSetTextAction()).performTextReplacement(first)
            }
            assertEquals(first, runBlocking { store.loadDraft()?.text })

            ActivityScenario.launch<QuickCaptureActivity>(entry).use {
                compose.onNodeWithText("恢复草稿").performScrollTo().performClick()
                waitForRestoredBody(first)
                compose.onNode(hasSetTextAction()).performTextReplacement(second)
            }
            assertEquals(second, runBlocking { store.loadDraft()?.text })

            ActivityScenario.launch<QuickCaptureActivity>(entry).use {
                compose.onNodeWithText("恢复草稿").performScrollTo().performClick()
                waitForRestoredBody(second)
                compose.onNode(hasSetTextAction()).assertTextContains(second)
            }
        } finally {
            runBlocking {
                if (store.loadDraft()?.text in listOf(first, second)) store.clearDraft()
            }
        }
    }

    private fun waitForRestoredBody(text: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasSetTextAction() and hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
