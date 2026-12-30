package cc.pscly.onememos.domain.util

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * 用于同步冲突决策的正文关系。
 *
 * 这个判断只用于决定是否需要保留本地恢复副本，不能代替用户对正文的最终取舍。
 */
enum class MemoTextRelation {
    SAME,
    SIMILAR,
    DIFFERENT,
}

object MemoTextSimilarity {
    private const val SHORT_TEXT_LIMIT = 512
    private const val SIMILARITY_THRESHOLD = 0.82
    private val HORIZONTAL_WHITESPACE = Regex("[ \\t]+")

    fun relation(left: String, right: String): MemoTextRelation {
        val normalizedLeft = normalize(left)
        val normalizedRight = normalize(right)
        if (normalizedLeft == normalizedRight) return MemoTextRelation.SAME
        if (normalizedLeft.isEmpty() || normalizedRight.isEmpty()) return MemoTextRelation.DIFFERENT

        val longest = max(normalizedLeft.length, normalizedRight.length)
        val shortest = min(normalizedLeft.length, normalizedRight.length)
        val lengthRatio = shortest.toDouble() / longest.toDouble()
        if (lengthRatio < 0.65) return MemoTextRelation.DIFFERENT

        val score =
            if (longest <= SHORT_TEXT_LIMIT) {
                levenshteinSimilarity(normalizedLeft, normalizedRight)
            } else {
                longTextSimilarity(normalizedLeft, normalizedRight, lengthRatio)
            }
        val threshold =
            when {
                longest <= 32 -> 0.90
                longest <= 128 -> 0.86
                else -> SIMILARITY_THRESHOLD
            }
        return if (score >= threshold) MemoTextRelation.SIMILAR else MemoTextRelation.DIFFERENT
    }

    /** 与冲突判断保持一致的归一化结果，便于测试和后续诊断。 */
    internal fun normalize(value: String): String {
        val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC)
        return normalized
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lineSequence()
            .map { line -> line.trimEnd(' ', '\t').replace(HORIZONTAL_WHITESPACE, " ") }
            .joinToString("\n")
    }

    private fun levenshteinSimilarity(left: String, right: String): Double {
        var previous = IntArray(right.length + 1) { it }
        var current = IntArray(right.length + 1)
        for (i in left.indices) {
            current[0] = i + 1
            for (j in right.indices) {
                current[j + 1] = min(
                    min(current[j] + 1, previous[j + 1] + 1),
                    previous[j] + if (left[i] == right[j]) 0 else 1,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return 1.0 - previous[right.length].toDouble() / max(left.length, right.length).toDouble()
    }

    private fun longTextSimilarity(left: String, right: String, lengthRatio: Double): Double {
        val leftGrams = trigrams(left)
        val rightGrams = trigrams(right)
        val unionSize = (leftGrams + rightGrams).size
        val jaccard =
            if (unionSize == 0) 0.0 else leftGrams.intersect(rightGrams).size.toDouble() / unionSize.toDouble()

        val prefix = commonPrefixLength(left, right)
        val suffix = commonSuffixLength(left, right, prefix)
        val edgeCoverage = (prefix + suffix).toDouble() / max(left.length, right.length).toDouble()
        return jaccard * 0.2 + edgeCoverage * 0.65 + lengthRatio * 0.15
    }

    private fun trigrams(value: String): Set<String> {
        if (value.length < 3) return setOf(value)
        return buildSet(value.length - 2) {
            for (index in 0..value.length - 3) add(value.substring(index, index + 3))
        }
    }

    private fun commonPrefixLength(left: String, right: String): Int {
        val limit = min(left.length, right.length)
        var index = 0
        while (index < limit && left[index] == right[index]) index++
        return index
    }

    private fun commonSuffixLength(left: String, right: String, prefix: Int): Int {
        val limit = min(left.length, right.length) - prefix
        var index = 0
        while (index < limit && left[left.length - 1 - index] == right[right.length - 1 - index]) index++
        return index
    }
}
