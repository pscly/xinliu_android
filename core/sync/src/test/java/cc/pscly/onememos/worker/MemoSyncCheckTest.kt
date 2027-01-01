package cc.pscly.onememos.worker

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import cc.pscly.onememos.core.network.MemosApi
import cc.pscly.onememos.core.network.MemosMemoExtrasApi
import cc.pscly.onememos.core.network.dto.CreateMemoRequestDto
import cc.pscly.onememos.core.network.dto.EmptyDto
import cc.pscly.onememos.core.network.dto.MemoDto
import cc.pscly.onememos.core.network.dto.UpdateMemoRequestDto
import cc.pscly.onememos.domain.model.AppSettings
import cc.pscly.onememos.domain.repository.SettingsRepository
import cc.pscly.onememos.domain.settings.MemoCheckStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Response
import java.lang.reflect.Proxy
import java.net.SocketTimeoutException
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resumeWithException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MemoSyncCheckTest {
    private val settings = MutableStateFlow(AppSettings(serverUrl = "https://me.pscly.net/", token = "test", currentUserCreator = "users/7"))
    private var existing: MemoDto? = null
    private val calls = mutableListOf<String>()
    private var onPatch: () -> Unit = {}
    private var afterCreate: () -> Unit = {}
    private var failDelete = false
    private var rejectCreate = false

    private inline fun <reified T> proxy(crossinline handler: (String, Array<out Any?>) -> Any): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            try {
                handler(method.name, args.orEmpty())
            } catch (e: java.io.IOException) {
                (args.last() as Continuation<*>).resumeWithException(e)
                COROUTINE_SUSPENDED
            }
        } as T

    private fun runCheck() = runBlocking {
        MemoSyncCheckImpl(
            ApplicationProvider.getApplicationContext(),
            proxy<SettingsRepository> { name, _ -> check(name == "getSettings"); settings },
            proxy<MemosApi> { name, args ->
                calls.add(name)
                val url = args[0] as String
                assertTrue(url.startsWith("https://me.pscly.net/api/v1/memos"))
                when (name) {
                    "createMemo" -> {
                        if (rejectCreate) throw HttpException(Response.error<Any>(401, "".toResponseBody()))
                        val request = args[1] as CreateMemoRequestDto
                        assertEquals("PRIVATE", request.visibility)
                        val id = url.substringAfter("?memoId=", "")
                        assertEquals(36, id.length)
                        existing = MemoDto(name = "memos/$id", creator = "users/7", state = "NORMAL", visibility = "PRIVATE",
                            content = request.content, updateTime = "2027-01-01T00:00:00Z")
                        afterCreate()
                        existing!!
                    }
                    "getMemo" -> existing ?: throw HttpException(Response.error<Any>(404, "".toResponseBody()))
                    "updateMemo" -> {
                        assertEquals("content", args[1])
                        assertEquals(existing!!.name, (args[2] as UpdateMemoRequestDto).name)
                        onPatch()
                        existing = existing!!.copy(content = (args[2] as UpdateMemoRequestDto).content, updateTime = "2027-01-01T00:00:01Z")
                        existing!!
                    }
                    else -> throw AssertionError(name)
                }
            },
            proxy<MemosMemoExtrasApi> { name, args ->
                calls.add(name)
                assertEquals("deleteMemo", name)
                assertEquals("https://me.pscly.net/api/v1/" + existing!!.name, args[0])
                if (!failDelete) existing = null
                EmptyDto()
            },
        ).run()
    }

    @Test fun privateRoundTripCleansUpAndChecksAbsence() {
        assertEquals(MemoCheckStatus.SUCCESS, runCheck().status)
        assertEquals(1, calls.count { it == "createMemo" })
        assertEquals(1, calls.count { it == "updateMemo" })
        assertEquals(listOf("deleteMemo", "getMemo"), calls.takeLast(2))
        assertEquals(null, existing)
    }

    @Test fun interruptedPatchCleansUpWithoutSendingAnotherWrite() {
        onPatch = { throw SocketTimeoutException("测试超时") }
        assertEquals(MemoCheckStatus.TIMEOUT, runCheck().status)
        assertEquals(1, calls.count { it == "updateMemo" })
        assertEquals(null, existing)
    }

    @Test fun foreignOrEditedNoteIsNeverRemoved() {
        onPatch = {
            existing = existing!!.copy(content = "用户改动")
            throw SocketTimeoutException("测试超时")
        }
        val result = runCheck()
        assertEquals(MemoCheckStatus.CLEANUP_UNCONFIRMED, result.status)
        assertTrue(!result.reference.isNullOrBlank())
        assertTrue("deleteMemo" !in calls)
    }

    @Test fun loginChangesStopFurtherWrites() {
        afterCreate = { settings.value = settings.value.copy(token = "") }
        assertEquals(MemoCheckStatus.CLEANUP_UNCONFIRMED, runCheck().status)
        assertEquals(listOf("createMemo"), calls)
    }

    @Test fun deleteRequiresConfirmedAbsence() {
        failDelete = true
        assertEquals(MemoCheckStatus.CLEANUP_UNCONFIRMED, runCheck().status)
        assertEquals(1, calls.count { it == "deleteMemo" })
    }

    @Test fun otherEndpointsNeverReceiveTestNotes() {
        settings.value = settings.value.copy(serverUrl = "https://example.invalid")
        assertEquals(MemoCheckStatus.UNAVAILABLE, runCheck().status)
        assertTrue(calls.isEmpty())
    }

    @Test fun rejectedLoginDoesNotCallAnotherEndpointOrClaimCleanup() {
        rejectCreate = true
        assertEquals(MemoCheckStatus.UNAVAILABLE, runCheck().status)
        assertEquals(listOf("createMemo"), calls)
    }

    @Test fun userAddedLocationProtectsTheCheckRecord() {
        onPatch = {
            existing = existing!!.copy(location = cc.pscly.onememos.core.network.dto.MemoLocationDto(latitude = 1.0, longitude = 2.0))
            throw SocketTimeoutException("测试超时")
        }
        assertEquals(MemoCheckStatus.CLEANUP_UNCONFIRMED, runCheck().status)
        assertTrue("deleteMemo" !in calls)
    }

    @Test fun busySyncDoesNotStartTheCheck() {
        val lock = MemosSyncWorker.syncMutex
        assertTrue(lock.tryLock())
        try {
            assertEquals(MemoCheckStatus.BUSY, runCheck().status)
            assertTrue(calls.isEmpty())
        } finally {
            lock.unlock()
        }
    }
}
