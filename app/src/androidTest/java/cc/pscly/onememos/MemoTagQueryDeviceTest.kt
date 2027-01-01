package cc.pscly.onememos

import android.os.Bundle
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cc.pscly.onememos.core.database.OneMemosDatabase
import cc.pscly.onememos.core.database.entity.MemoAttachmentEntity
import cc.pscly.onememos.core.database.entity.MemoEntity
import cc.pscly.onememos.core.database.model.MemoTagRow
import cc.pscly.onememos.domain.derived.MemoDerivedFieldsDeriver
import cc.pscly.onememos.domain.model.MemoServerState
import cc.pscly.onememos.domain.model.MemoVisibility
import cc.pscly.onememos.domain.model.SyncStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

/** 仅测 Room 查询与结果映射。使用独立内存库；断言结果一致，耗时仅报告，避免设备负载影响判定。 */
class MemoTagQueryDeviceTest {
    @Test fun compareTagProjectionWithFullRelations() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "cc.pscly.onememos.dev")
        val db = Room.inMemoryDatabaseBuilder(context, OneMemosDatabase::class.java).build()
        val dao = db.memoDao()
        val version = MemoDerivedFieldsDeriver.CURRENT_VERSION
        try {
            db.withTransaction {
                repeat(2000) { index ->
                    val id = "sample-$index"
                    val body = "内容示例".repeat(36) + " #标签${index % 20}"
                    val memo = MemoEntity(
                        uuid = id, serverId = "memos/$index", creator = "users/1", content = body,
                        plainPreview = body.take(50), tagsText = "\n标签${index % 20}\n",
                        derivedVersion = if (index % 100 == 0) 0 else version,
                        createdAt = index.toLong(), updatedAt = index.toLong(),
                        serverState = MemoServerState.NORMAL, visibility = MemoVisibility.PRIVATE,
                        pinned = false, syncStatus = SyncStatus.SYNCED, lastSyncError = null,
                    )
                    dao.upsertMemo(memo)
                    if (index % 8 == 0) {
                        dao.upsertAttachments(listOf(MemoAttachmentEntity(
                            memoUuid = id, localUri = null, remoteName = "attachments/$index",
                            filename = "sample.png", mimeType = "image/png", createdAt = index.toLong(),
                        )))
                    }
                }
            }
            for (limit in listOf(1000, -1)) {
                suspend fun full() = if (limit < 0) dao.observeAllMemos().first() else dao.observeRecentMemos(limit).first()
                suspend fun projected() = dao.observeTagRows(version, limit).first()
                val expected = full().map { (m) ->
                    MemoTagRow(m.serverId, m.creator, m.visibility, m.tagsText, m.content.takeIf { m.derivedVersion < version })
                }
                assertEquals(if (limit < 0) 2000 else limit, expected.size)
                assertEquals(expected, projected())
                val fullUs = mutableListOf<Long>()
                val projectedUs = mutableListOf<Long>()
                // 交替先后顺序。前四轮预热，保留后十五轮的中位数。
                repeat(19) { index ->
                    suspend fun timeFull() { fullUs += measureNanoTime { assertEquals(expected.size, full().size) } / 1000 }
                    suspend fun timeProjected() { projectedUs += measureNanoTime { assertEquals(expected.size, projected().size) } / 1000 }
                    if (index % 2 == 0) {
                        timeFull()
                        timeProjected()
                    } else {
                        timeProjected()
                        timeFull()
                    }
                }
                instrumentation.sendStatus(2, Bundle().apply {
                    putString("tagQueryUs", "rows=${expected.size} full=${fullUs.drop(4).sorted()[7]} projection=${projectedUs.drop(4).sorted()[7]}")
                })
            }
        } finally {
            db.close()
        }
    }
}
