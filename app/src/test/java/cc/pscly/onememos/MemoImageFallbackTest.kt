package cc.pscly.onememos

import android.app.Application
import android.graphics.drawable.ColorDrawable
import androidx.test.core.app.ApplicationProvider
import cc.pscly.onememos.core.network.memoImageModel
import coil.ImageLoader
import coil.decode.DataSource
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MemoImageFallbackTest {
    private val cache = "file:///tmp/test-cache"
    private val local = "content://files/test"
    private val base = "https://example.invalid"
    private val attachment = "attachments/1"
    private val remote = "$base/file/$attachment/test.png?thumbnail=true"

    private fun load(valid: String): List<Any> = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val calls = mutableListOf<Any>()
        val loader = ImageLoader.Builder(context).components {
            add(MemoImageFallback())
            add(coil.intercept.Interceptor { chain ->
                val request = chain.request
                calls.add(request.data)
                if (request.data == valid) SuccessResult(ColorDrawable(), request, DataSource.MEMORY)
                else ErrorResult(null, request, FileNotFoundException())
            })
        }.build()
        try {
            val model = memoImageModel(cache, local, base, attachment, "test.png", "image/png", thumbnail = true)
            val result = loader.execute(ImageRequest.Builder(context).data(model).size(48).build())
            assertTrue(result is SuccessResult)
            calls
        } finally {
            loader.shutdown()
        }
    }

    @Test fun staleCacheAndExpiredFilePermissionFallBackToRemote() {
        assertEquals(listOf(cache, local, remote), load(remote))
    }

    @Test fun workingLocalSourcesNeverRequestTheNetwork() {
        assertEquals(listOf(cache), load(cache))
        assertEquals(listOf(cache, local), load(local))
    }

    @Test fun localOnlyAndNonImageFilesDoNotGenerateDownloadUrls() {
        assertEquals(local, memoImageModel(null, local, base, null, "test.png", "image/png", false))
        assertEquals(null, memoImageModel(null, null, base, attachment, "test.pdf", "application/pdf", false))
    }
}
