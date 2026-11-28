package cc.pscly.onememos.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.TextUnit
import cc.pscly.onememos.domain.model.ThemeTexture
import cc.pscly.onememos.ui.theme.InkBorder
import cc.pscly.onememos.ui.theme.InkShape
import cc.pscly.onememos.ui.theme.InkSpacing
import cc.pscly.onememos.ui.theme.LocalThemeTexture

/**
 * 国漫风“信纸/奏折”容器：
 * - 自绘背景横线与左侧朱砂竖线
 * - 内容区域可滚动，且横线会随滚动做偏移，保持纸张质感
 *
 * 说明：抽出该容器后，编辑态/只读态/Markdown 预览都能复用同一套底层风格，便于扩展。
 *
 * 质感分支：
 * - [ThemeTexture.SCROLL]：保持上述卷轴表现；
 * - [ThemeTexture.MINIMAL]：清简风，不绘横线与朱砂竖线，仅保留发丝边框，
 *   默认内边距改用 InkSpacing 的 Minimal 语义别名（更大留白）。
 *
 * 高度策略：
 * - [fillMaxSize] 为 `true`（默认，编辑器/长文场景）：内容强制填满传入约束的最大高度；
 * - [fillMaxSize] 为 `false`（悬浮速记等随文自适应场景）：内容高度随文本增长，
 *   由外层 `heightIn(min, max)` 决定可视行数，超出后内部滚动。
 */
@Composable
fun ScrollPaper(
    modifier: Modifier = Modifier,
    lineHeight: TextUnit = InkSpacing.LinePitch,
    fillMaxSize: Boolean = true,
    contentPadding: PaddingValues =
        if (LocalThemeTexture.current == ThemeTexture.MINIMAL) {
            PaddingValues(
                start = InkSpacing.PaperPaddingStartMinimal,
                end = InkSpacing.PaperPaddingEndMinimal,
                top = InkSpacing.PaperPaddingVMinimal,
                bottom = InkSpacing.PaperPaddingVMinimal,
            )
        } else {
            PaddingValues(
                start = InkSpacing.PaperPaddingStart,
                end = InkSpacing.PaperPaddingEnd,
                top = InkSpacing.PaperPaddingV,
                bottom = InkSpacing.PaperPaddingV,
            )
        },
    content: @Composable (contentModifier: Modifier) -> Unit,
) {
    val texture = LocalThemeTexture.current
    val shape = InkShape.Paper
    val scrollState = rememberScrollState()
    val density = LocalDensity.current

    val lineHeightPx = remember(density, lineHeight) { with(density) { lineHeight.toPx() } }
    val topPaddingPx = remember(density, contentPadding) { with(density) { contentPadding.calculateTopPadding().toPx() } }
    val marginLineX = remember(density) { with(density) { InkSpacing.MarginLineX.toPx() } }

    val borderColor =
        MaterialTheme.colorScheme.outline.copy(
            alpha = if (texture == ThemeTexture.MINIMAL) InkBorder.CardOutlineMinimal else InkBorder.CardOutlineScroll,
        )
    val lineColor = MaterialTheme.colorScheme.outline.copy(alpha = InkBorder.PaperRuleLine)
    val marginColor = MaterialTheme.colorScheme.primary.copy(alpha = InkBorder.MarginLine)

    // 清简质感：无横线、无朱砂竖线，跳过重绘缓存以省去每帧绘制
    val textureModifier =
        if (texture == ThemeTexture.SCROLL) {
            Modifier.drawWithCache {
                // 性能优化：
                // - 把横线路径缓存起来（尺寸不变时复用），每帧仅做一次 Y 方向平移；
                // - 首条横线从 topPaddingPx + lineHeightPx 开始，让每一行文字稳稳落在格线上。
                val strokeWidth = InkBorder.Hairline.toPx()
                val linesPath = Path().apply {
                    var y = topPaddingPx + lineHeightPx
                    val endY = size.height + lineHeightPx
                    while (y <= endY) {
                        moveTo(0f, y)
                        lineTo(size.width, y)
                        y += lineHeightPx
                    }
                }

                onDrawBehind {
                    val scrollOffset = scrollState.value.toFloat()
                    val offsetY = -((scrollOffset % lineHeightPx))

                    // 横线：随滚动偏移，像“纸张内容在移动”
                    withTransform({ translate(top = offsetY) }) {
                        drawPath(
                            path = linesPath,
                            color = lineColor,
                            style = Stroke(width = strokeWidth),
                        )
                    }

                    // 左侧朱砂竖线：带一点“奏折”味道
                    drawLine(
                        color = marginColor,
                        start = Offset(marginLineX, 0f),
                        end = Offset(marginLineX, size.height),
                        strokeWidth = strokeWidth,
                    )
                }
            }
        } else {
            Modifier
        }

    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(width = InkBorder.Hairline, color = borderColor, shape = shape)
            .then(textureModifier)
            .padding(contentPadding),
    ) {
        content(
            Modifier
                .then(if (fillMaxSize) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                .verticalScroll(scrollState),
        )
    }
}
