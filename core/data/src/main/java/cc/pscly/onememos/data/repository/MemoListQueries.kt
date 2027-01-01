package cc.pscly.onememos.data.repository

import cc.pscly.onememos.core.database.dao.MemoDao
import cc.pscly.onememos.core.database.model.LegacyMemoPair
import cc.pscly.onememos.domain.derived.MemoDerivedFieldsDeriver
import cc.pscly.onememos.domain.derived.TagsTextCodec
import cc.pscly.onememos.domain.model.MemoVisibility
import cc.pscly.onememos.domain.repository.SettingsRepository
import cc.pscly.onememos.domain.tag.TagExtractor
import cc.pscly.onememos.domain.tag.TagStat
import cc.pscly.onememos.domain.util.MemoTextRelation
import cc.pscly.onememos.domain.util.MemoTextSimilarity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.Instant

/** 精确识别旧版自动写入的三行说明。缺失原文、损坏或用户自行编写的说明一律保留。 */
internal fun LegacyMemoPair.isDuplicate(): Boolean {
    val parts = content.split('\n', limit = 5)
    if (parts.size != 5 || parts[3].isNotEmpty() || parts[4].isBlank()) return false
    if (!parts[1].startsWith("本地编辑时间：") || !parts[2].startsWith("服务器更新时间：")) return false
    if (runCatching {
            Instant.parse(parts[1].substringAfter('：'))
            Instant.parse(parts[2].substringAfter('：'))
        }.isFailure
    ) return false
    return MemoTextSimilarity.relation(parts[4], original) == MemoTextRelation.SAME
}

private data class TagScope(val creator: String, val all: Boolean, val loggedIn: Boolean)

/** 只订阅标签和可见性，派生字段尚未回填时才读正文。输入搜索词、进度及主题变化不触发重算。 */
internal fun MemoDao.observeVisibleTagStats(settings: SettingsRepository, limit: Int?): Flow<List<TagStat>> =
    combine(
        observeTagRows(MemoDerivedFieldsDeriver.CURRENT_VERSION, limit ?: -1).distinctUntilChanged(),
        settings.settings.map {
            TagScope(it.currentUserCreator.trim(), it.dev2Unlocked && it.dev2ShowPublicWorkspaceMemos, it.token.isNotBlank())
        }.distinctUntilChanged(),
    ) { rows, scope ->
        var creator = scope.creator
        if (creator.isBlank() && !scope.all && scope.loggedIn) {
            creator = rows.asSequence()
                .filter { !it.serverId.isNullOrBlank() && it.visibility != MemoVisibility.PUBLIC }
                .mapNotNull { it.creator?.trim()?.takeIf(String::isNotBlank) }
                .distinct().take(2).singleOrNull().orEmpty()
            if (creator.isNotBlank()) settings.setCurrentUserCreator(creator)
        }
        val counts = mutableMapOf<String, Int>()
        for (row in rows) {
            if (!scope.all && !row.serverId.isNullOrBlank() &&
                (row.visibility == MemoVisibility.PUBLIC || creator.isBlank() || row.creator != creator)
            ) continue
            val tags = row.fallbackContent?.let(TagExtractor::extractAll) ?: TagsTextCodec.decode(row.tagsText)
            for (tag in tags) counts[tag] = (counts[tag] ?: 0) + 1
        }
        counts.map { TagStat(it.key, it.value) }
            .sortedWith(compareByDescending<TagStat> { it.count }.thenBy { it.name })
    }.distinctUntilChanged().flowOn(Dispatchers.Default)
