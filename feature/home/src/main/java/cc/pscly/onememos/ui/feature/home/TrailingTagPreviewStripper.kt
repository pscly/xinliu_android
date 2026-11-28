package cc.pscly.onememos.ui.feature.home

/**
 * 首页随笔卡片预览专用的尾置 `#标签` 去重工具：
 *
 * - 首页卡片下方已经以纸墨芯片展示了可见标签，若正文末尾（独立尾行或末行结尾）恰好重复写了这些 `#标签`，
 *   在列表预览中温和隐去，避免「正文一遍、芯片又一遍」的视觉重复。
 * - 绝不修改原始存储内容（进入编辑器仍完整保留）。
 * - 若整条随笔只有标签没有其他文字，保留原文，不把预览剥空。
 */
internal object TrailingTagPreviewStripper {
    // 匹配行尾紧跟的 `#标签`：允许前置空格，也允许直接紧贴中文标点/汉字（如 `甜味。#日常`），
    // 仅排除英文字母/数字/下划线后紧跟 `#` 的情况，避免误伤 `C#` 或代码片段。
    private val trailingInlineTagRegex = Regex("""[ \t]*(?<![A-Za-z0-9_])#([^\s#]+)[ \t]*$""")

    fun strip(
        text: String,
        visibleTags: List<String>,
    ): String {
        if (text.isBlank() || visibleTags.isEmpty()) return text
        val visibleSet = visibleTags.toSet()

        val lines = text.lines().toMutableList()
        while (lines.isNotEmpty() && lines.last().isBlank()) {
            lines.removeAt(lines.lastIndex)
        }
        if (lines.isEmpty()) return text

        // 1. 剥除末尾连续的「纯 #标签 行」（只要该行每个 token 都是已展示的 #标签）
        while (lines.isNotEmpty() && isPureVisibleTagLine(lines.last(), visibleSet)) {
            lines.removeAt(lines.lastIndex)
            while (lines.isNotEmpty() && lines.last().isBlank()) {
                lines.removeAt(lines.lastIndex)
            }
        }
        if (lines.isEmpty()) return text

        // 2. 剥除最后一行末尾紧跟的已展示 #标签（例如 "空气里都是微凉的甜味。 #日常"）
        var lastLine = lines.last()
        while (true) {
            val match = trailingInlineTagRegex.find(lastLine) ?: break
            val tagName = match.groupValues[1]
            if (tagName !in visibleSet) break
            val candidate = lastLine.substring(0, match.range.first).trimEnd()
            if (candidate.isBlank()) break
            lastLine = candidate
        }
        lines[lines.lastIndex] = lastLine

        val result = lines.joinToString("\n").trimEnd()
        return if (result.isBlank()) text else result
    }

    private fun isPureVisibleTagLine(
        line: String,
        visibleSet: Set<String>,
    ): Boolean {
        val tokens = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return false
        return tokens.all { token ->
            token.startsWith("#") && token.length > 1 && token.substring(1) in visibleSet
        }
    }
}
