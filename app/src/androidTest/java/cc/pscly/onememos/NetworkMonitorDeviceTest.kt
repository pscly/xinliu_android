package cc.pscly.onememos

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cc.pscly.onememos.worker.NetworkMonitor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 在已解锁、有网络的测试机上运行。只检查内测包的连接状态，不切换系统网络或访问账号。 */
class NetworkMonitorDeviceTest {
    @Test fun foregroundNetworkMatchesSystemAfterBackgroundStart() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "cc.pscly.onememos.dev")
        val device = UiDevice.getInstance(instrumentation)
        val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
        val component = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)?.component)
        device.pressHome()
        device.waitForIdle(1500)
        val monitor = NetworkMonitor(context)
        delay(1000)
        val backgroundOnline = monitor.isOnline.value
        device.executeShellCommand("am start -W -n ${component.flattenToShortString()}")
        assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)), 10_000))
        assumeTrue(manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
        withTimeout(5000) { monitor.isOnline.first { it } }
        delay(500)
        instrumentation.sendStatus(2, Bundle().apply {
            putString("networkCheck", "background=$backgroundOnline foreground=${monitor.isOnline.value}")
        })
        assertTrue(monitor.isOnline.value)
    }
}
