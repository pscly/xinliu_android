package cc.pscly.onememos.domain.util

import org.junit.Assert.assertEquals
import org.junit.Test

class MemoTextSimilarityTest {
    @Test
    fun sameText_ignoresPastedBomInvisibleSpaceAndOuterBlankLines() {
        assertEquals(MemoTextRelation.SAME, MemoTextSimilarity.relation("\uFEFF\n今天\u200B记录\n\n", "今天记录"))
    }

    @Test
    fun longTextWithTwoSmallEdits_isSimilar() {
        val text = "项目的长文内容。".repeat(2000)
        assertEquals(MemoTextRelation.SIMILAR, MemoTextSimilarity.relation("甲" + text + "乙", "丙" + text + "丁"))
    }

    @Test
    fun sameText_ignoresUnicodeFormLineEndingsAndTrailingWhitespace() {
        assertEquals(
            MemoTextRelation.SAME,
            MemoTextSimilarity.relation("ＡＢＣ\r\n第二行  ", "ABC\n第二行"),
        )
    }

    @Test
    fun shortTextWithMeaningfulChange_isDifferent() {
        assertEquals(
            MemoTextRelation.DIFFERENT,
            MemoTextSimilarity.relation("今天完成登录", "明天完成登录"),
        )
    }

    @Test
    fun longerTextWithSmallEdit_isSimilar() {
        val original = "项目同步说明：" + "保留用户可以恢复的本地版本。".repeat(20)
        val edited = original.replaceFirst("同步说明", "同步方案")
        assertEquals(MemoTextRelation.SIMILAR, MemoTextSimilarity.relation(original, edited))
    }

    @Test
    fun clearlyDifferentLongText_isDifferent() {
        val left = "苹果、香蕉、橙子。".repeat(80)
        val right = "服务器、网络、数据库。".repeat(80)
        assertEquals(MemoTextRelation.DIFFERENT, MemoTextSimilarity.relation(left, right))
    }

    @Test
    fun emptyText_onlyMatchesEmptyText() {
        assertEquals(MemoTextRelation.SAME, MemoTextSimilarity.relation("", ""))
        assertEquals(MemoTextRelation.DIFFERENT, MemoTextSimilarity.relation("", "内容"))
    }

    @Test
    fun largeText_completesWithoutQuadraticLevenshtein() {
        val original = "a".repeat(20_000)
        val edited = original.substring(0, 19_999) + "b"
        assertEquals(MemoTextRelation.SIMILAR, MemoTextSimilarity.relation(original, edited))
    }
}
