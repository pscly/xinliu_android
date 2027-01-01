package cc.pscly.onememos.core.network

import android.app.Application
import cc.pscly.onememos.di.NetworkModule
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MemoNetworkPrivacyTest {
    @Test fun failureLogsContainNoRecordPathOrErrorDetails() {
        val guard = IpFamilyEventListener(IpFamilyDns())
        val call = OkHttpClient().newCall(
            Request.Builder().url("https://example.invalid/api/v1/memos/private-record-id").build(),
        )
        val error = SocketTimeoutException("contains-private-details")
        ShadowLog.clear()
        guard.connectFailed(call, InetSocketAddress.createUnresolved("example.invalid", 443), Proxy.NO_PROXY, null, error)
        guard.callFailed(call, error)
        val messages = ShadowLog.getLogsForTag("MemoNet").joinToString { it.msg }
        assertTrue(messages.contains("example.invalid"))
        assertTrue(messages.contains("SocketTimeoutException"))
        assertFalse(messages.contains("private-record-id"))
        assertFalse(messages.contains("contains-private-details"))
    }

    @Test fun memoTransportHasItsOwnPoolAndBoundedWaitWithoutChangingTheImageClient() {
        val base = OkHttpClient()
        val transport = NetworkModule.provideRetrofit(base, IpFamilyDns()).callFactory() as OkHttpClient
        assertTrue(base.connectionPool !== transport.connectionPool)
        org.junit.Assert.assertEquals(10_000, base.readTimeoutMillis)
        org.junit.Assert.assertEquals(25_000, transport.readTimeoutMillis)
        org.junit.Assert.assertEquals(20_000, transport.writeTimeoutMillis)
        org.junit.Assert.assertEquals(base.connectTimeoutMillis, transport.connectTimeoutMillis)
    }

    @Test fun retireIdleConnectionsOnTransportFailureButNotOnCancellation() {
        var retirements = 0
        val listener = IpFamilyEventListener(IpFamilyDns()) { retirements++ }
        val call = OkHttpClient().newCall(Request.Builder().url("https://example.invalid/api/v1/memos").build())
        listener.callFailed(call, SocketTimeoutException())
        listener.callFailed(call, java.net.SocketException("reset"))
        listener.callFailed(call, java.io.IOException("other"))
        call.cancel()
        listener.callFailed(call, SocketTimeoutException())
        org.junit.Assert.assertEquals(2, retirements)
    }
}
