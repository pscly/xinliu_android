package cc.pscly.onememos.worker

import android.content.Context
import androidx.room.Room
import cc.pscly.onememos.core.database.OneMemosDatabase
import cc.pscly.onememos.core.network.MemosApi
import cc.pscly.onememos.core.network.MemosMemoExtrasApi
import cc.pscly.onememos.core.network.MemosUrls
import cc.pscly.onememos.core.network.dto.CreateMemoRequestDto
import cc.pscly.onememos.core.network.dto.MemoDto
import cc.pscly.onememos.core.network.dto.UpdateMemoRequestDto
import cc.pscly.onememos.domain.model.AppSettings
import cc.pscly.onememos.domain.model.SyncStatus
import cc.pscly.onememos.domain.repository.SettingsRepository
import cc.pscly.onememos.domain.settings.MemoCheckResult
import cc.pscly.onememos.domain.settings.MemoCheckStatus
import cc.pscly.onememos.domain.settings.MemoSyncCheck
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import javax.inject.Inject

/** 仅用户确认后运行。与正常同步共用互斥锁，避免主库拉入临时记录。 */
class MemoSyncCheckImpl @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val api: MemosApi,
    private val extras: MemosMemoExtrasApi,
) : MemoSyncCheck {
    override suspend fun run(): MemoCheckResult {
        val lock = MemosSyncWorker.syncMutex
        if (!lock.tryLock()) return MemoCheckResult(MemoCheckStatus.BUSY)
        try {
            val account = settings.settings.first()
            val base = account.serverUrl.trim().trimEnd('/')
            if (account.token.isBlank() || account.currentUserCreator.isBlank() ||
                base !in listOf(MemosUrls.DEFAULT_MEMOS_SERVER_URL, MemosUrls.LEGACY_MEMOS_SERVER_URL).map { it.trimEnd('/') }
            ) return MemoCheckResult(MemoCheckStatus.UNAVAILABLE)
            return RoundTrip(account, base).execute()
        } finally {
            lock.unlock()
        }
    }

    private inner class RoundTrip(val account: AppSettings, val base: String) {
        private val id = UUID.randomUUID().toString()
        private val original = "心流线路检查 $id · 1"
        private val edited = "心流线路检查 $id · 2"
        private var name = "memos/$id"
        private val url get() = MemosUrls.memo(base, name)

        private suspend fun sameAccount(): Boolean {
            val latest = settings.settings.first()
            return latest.serverUrl == account.serverUrl && latest.token == account.token &&
                latest.currentUserCreator == account.currentUserCreator
        }

        private fun matches(memo: MemoDto): Boolean =
            memo.name == name && memo.creator == account.currentUserCreator &&
                memo.visibility == "PRIVATE" && memo.state == "NORMAL" && memo.pinned != true &&
                memo.location == null && memo.parent.isNullOrBlank() &&
                memo.attachments.isNullOrEmpty() && memo.relations.isNullOrEmpty() && memo.reactions.isNullOrEmpty() &&
                (memo.content == original || memo.content == edited)

        suspend fun execute(): MemoCheckResult {
            val start = System.nanoTime()
            var createdOrUncertain = false
            var cleaned = false
            val result = try {
                withTimeout(90_000) {
                    check(sameAccount())
                    createdOrUncertain = true
                    val created = createMemoWithReceipt(
                        api, base, id, account.currentUserCreator,
                        CreateMemoRequestDto(state = "NORMAL", content = original, visibility = "PRIVATE", pinned = false),
                        onRejected = { createdOrUncertain = false },
                    )
                    // 兼容由服务器分配编号的情况，绝不接受跨资源地址。
                    val serverName = created.name.orEmpty()
                    check(serverName.matches(Regex("memos/[a-zA-Z0-9_-]{1,64}")))
                    name = serverName
                    check(matches(created) && sameAccount())
                    val first = api.getMemo(url)
                    check(matches(first) && first.content == original && sameAccount())
                    api.updateMemo(url, "content", UpdateMemoRequestDto(name = name, content = edited))
                    verifyRepeatedReads()
                    check(name == "memos/$id")
                }
                MemoCheckStatus.SUCCESS
            } catch (_: TimeoutCancellationException) {
                MemoCheckStatus.TIMEOUT
            } catch (e: CancellationException) {
                throw e
            } catch (_: SocketTimeoutException) {
                MemoCheckStatus.TIMEOUT
            } catch (_: IOException) {
                MemoCheckStatus.NETWORK
            } catch (e: HttpException) {
                if (e.code() == 401 || e.code() == 403) MemoCheckStatus.UNAVAILABLE else MemoCheckStatus.NETWORK
            } catch (_: Exception) {
                MemoCheckStatus.UNEXPECTED_RESPONSE
            } finally {
                // 页面退出时仍完成有限时的核验和清理。网络不确定则保留查找线索。
                cleaned = !createdOrUncertain || withContext(NonCancellable) {
                    runCatching { withTimeout(65_000) { cleanUp() } }.getOrDefault(false)
                }
            }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000
            return if (cleaned) MemoCheckResult(result, elapsedMs)
            else MemoCheckResult(MemoCheckStatus.CLEANUP_UNCONFIRMED, elapsedMs, id.take(8))
        }

        /** 用真实回读结果在独立内存库重放同文与近似编辑，不改动个人库。 */
        private suspend fun verifyRepeatedReads() = withContext(Dispatchers.IO) {
            val db = Room.inMemoryDatabaseBuilder(context, OneMemosDatabase::class.java).build()
            try {
                val dao = db.memoDao()
                for ((index, text) in listOf("$edited\r\n", original, original).withIndex()) {
                    check(sameAccount())
                    val remote = api.getMemo(url)
                    check(matches(remote) && remote.content == edited)
                    val row = remote.toMemoEntity(null).copy(
                        content = text, updatedAt = 0, syncStatus = SyncStatus.SYNCING,
                    )
                    dao.upsertMemo(row)
                    check(acceptNewerRemote(dao, checkNotNull(dao.getMemo(row.uuid)), remote))
                    val versions = dao.localVersions(row.uuid)
                    if (index == 0) check(versions.isEmpty()) else check(versions.single().content == original)
                }
                check(dao.observeAllMemos().first().single().memo.content == edited && dao.pendingMemoUuids().isEmpty())
            } finally {
                db.close()
            }
        }

        private suspend fun readOrAbsent(): MemoDto? = try {
            api.getMemo(url)
        } catch (e: HttpException) {
            if (e.code() != 404) throw e
            null
        }

        private suspend fun cleanUp(): Boolean {
            if (!sameAccount()) return false
            val current = readOrAbsent() ?: return true
            if (!matches(current) || !sameAccount()) return false
            try {
                extras.deleteMemo(url)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 删除回执可能丢失，以下一次读取确认结果，不重复删除。
            }
            return sameAccount() && readOrAbsent() == null
        }
    }
}
