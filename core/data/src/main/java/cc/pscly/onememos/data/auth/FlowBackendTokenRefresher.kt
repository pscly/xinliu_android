package cc.pscly.onememos.data.auth

import android.os.SystemClock
import cc.pscly.onememos.core.network.FlowAuthRequest
import cc.pscly.onememos.core.network.FlowBackendApi
import cc.pscly.onememos.core.network.MemosCurrentUserResolver
import cc.pscly.onememos.core.network.MemosUrls
import cc.pscly.onememos.domain.model.LoginMode
import cc.pscly.onememos.domain.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 在 App 前台可见时，向 Flow Backend 换取最新 token。
 *
 * 约束：
 * - 仅当登录方式为 BACKEND 且本机已保存账号密码时才会请求。
 * - 失败不抛异常、不阻塞 UI。
 * - 并发保护：同一时刻只允许一个刷新在飞行中。
 */
@Singleton
class FlowBackendTokenRefresher @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val flowBackendApi: FlowBackendApi,
    private val flowBackendCredentialStorage: FlowBackendCredentialStorage,
    private val currentUserResolver: MemosCurrentUserResolver,
) {
    private val mutex = Mutex()
    // 自动刷新失败后，短时间反复切换前后台不应反复提交登录。与手动登录、随笔同步互不阻塞。
    private var retryAfterMs = 0L
    private var failedCreator: String? = null

    suspend fun refreshIfPossible() {
        mutex.withLock {
            val settings = settingsRepository.settings.first()
            if (settings.loginMode != LoginMode.BACKEND) return
            if (settings.currentUserCreator == failedCreator && SystemClock.elapsedRealtime() < retryAfterMs) return
            val cred = flowBackendCredentialStorage.get() ?: return

            val resp = try {
                flowBackendApi.login(FlowAuthRequest(username = cred.username, password = cred.password))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                failedCreator = settings.currentUserCreator
                retryAfterMs = SystemClock.elapsedRealtime() + 60_000
                return
            } catch (_: Exception) {
                return
            }
            failedCreator = null
            retryAfterMs = 0L
            if (!resp.isSuccessful) return
            val payload = resp.body()
            val token = payload?.data?.token?.trim().orEmpty().ifBlank { payload?.token?.trim().orEmpty() }
            val backendServerUrl =
                payload?.data?.serverUrl?.trim().orEmpty().ifBlank { payload?.serverUrl?.trim().orEmpty() }
            if (token.isBlank()) return

            // 登录请求返回期间可能切换了线路、账号或已退出，不能把旧地址和登录态写回。
            val latest = settingsRepository.settings.first()
            if (latest.loginMode != LoginMode.BACKEND || latest.token != settings.token ||
                latest.currentUserCreator != settings.currentUserCreator
            ) return
            val serverUrl = latest.serverUrl.ifBlank {
                if (latest.dev2Unlocked) backendServerUrl else MemosUrls.DEFAULT_MEMOS_SERVER_URL
            }
            if (serverUrl.isBlank()) return
            if (serverUrl != latest.serverUrl) settingsRepository.setServerUrl(serverUrl)
            if (token != latest.token) settingsRepository.setToken(token)

            currentUserResolver.resolve(serverUrl, bearerToken = token)?.let { creator ->
                if (creator.isNotBlank() && creator != latest.currentUserCreator) {
                    settingsRepository.setCurrentUserCreator(creator)
                }
            }
        }
    }
}
