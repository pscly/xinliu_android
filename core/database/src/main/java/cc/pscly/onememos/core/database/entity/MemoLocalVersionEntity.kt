package cc.pscly.onememos.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 同一条随笔的本地历史，不进入时间线、搜索、标签统计或上传队列。 */
@Entity(
    tableName = "memo_local_versions",
    indices = [Index("memoUuid")],
    foreignKeys = [
        ForeignKey(
            entity = MemoEntity::class,
            parentColumns = ["uuid"],
            childColumns = ["memoUuid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MemoLocalVersionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memoUuid: String,
    val content: String,
    val editedAt: Long,
    val relation: String,
    val attachmentsJson: String,
)
