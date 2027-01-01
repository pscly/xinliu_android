package cc.pscly.onememos.worker

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class NetworkMonitorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val cm = context.getSystemService(ConnectivityManager::class.java)!!
    private val first = ShadowNetwork.newInstance(101)
    private val second = ShadowNetwork.newInstance(102)

    private fun monitorWithoutActiveSnapshot(): Pair<NetworkMonitor, ConnectivityManager.NetworkCallback> {
        val shadow = shadowOf(cm)
        // 后台启动时 activeNetwork 可能为空。系统回调先于同步查询给出能力和解封通知。
        shadow.setDefaultNetworkActive(false)
        val before = shadow.networkCallbacks.toSet()
        val monitor = NetworkMonitor(context)
        return monitor to (shadow.networkCallbacks - before).single()
    }

    private fun capabilities(online: Boolean): NetworkCapabilities {
        val caps = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        else shadowOf(caps).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return caps
    }

    @Test fun foregroundUnblockRecoversWithNoNetworkSwitch() {
        val (monitor, callback) = monitorWithoutActiveSnapshot()
        assertFalse(monitor.isOnline.value)
        callback.onAvailable(first)
        callback.onCapabilitiesChanged(first, capabilities(true))
        callback.onBlockedStatusChanged(first, true)
        assertFalse(monitor.isOnline.value)
        callback.onBlockedStatusChanged(first, false)
        assertTrue(monitor.isOnline.value)
        callback.onCapabilitiesChanged(first, capabilities(false))
        assertFalse(monitor.isOnline.value)
        callback.onBlockedStatusChanged(first, false)
        assertFalse(monitor.isOnline.value)
    }

    @Test fun staleCallbacksFromPreviousNetworkCannotHideReplacement() {
        val (monitor, callback) = monitorWithoutActiveSnapshot()
        callback.onAvailable(first)
        callback.onCapabilitiesChanged(first, capabilities(true))
        callback.onBlockedStatusChanged(first, true)
        callback.onAvailable(second)
        callback.onCapabilitiesChanged(second, capabilities(true))
        assertTrue(monitor.isOnline.value)
        callback.onBlockedStatusChanged(first, true)
        callback.onCapabilitiesChanged(first, capabilities(false))
        callback.onLost(first)
        assertTrue(monitor.isOnline.value)
        callback.onLost(second)
        assertFalse(monitor.isOnline.value)
        callback.onBlockedStatusChanged(second, false)
        assertFalse(monitor.isOnline.value)
    }
}
