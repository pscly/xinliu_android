package cc.pscly.onememos.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import cc.pscly.onememos.ui.theme.InkBorder
import cc.pscly.onememos.ui.theme.InkShape
import cc.pscly.onememos.ui.theme.InkSpacing

/**
 * 纸墨分段切换条（替代原生 Material 3 TabRow 的粗底线）：
 * - 浅宣纸底槽 + 极淡发丝边；
 * - 选中项呈朱砂浅底 + 朱砂发丝边 + 粗体字，与设置页选项片同源；
 * - 每项满足 ≥ 48dp 最小触控高度，保留 Role.Tab / selected 语义。
 */
@Composable
fun InkSegmentedTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = InkShape.Card,
        color = scheme.surfaceVariant.copy(alpha = 0.42f),
        border = BorderStroke(InkBorder.Hairline, scheme.outline.copy(alpha = InkBorder.CardOutlineScroll)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(InkSpacing.X4),
            horizontalArrangement = Arrangement.spacedBy(InkSpacing.X4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { index, label ->
                val isSelected = index == selectedIndex
                val interactionSource = remember(index) { MutableInteractionSource() }
                Surface(
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = InkSpacing.TouchTargetMin)
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(index) },
                            )
                            .semantics(mergeDescendants = true) {
                                selected = isSelected
                                role = Role.Tab
                            },
                    shape = InkShape.Chip,
                    color = if (isSelected) scheme.surface else scheme.surface.copy(alpha = 0f),
                    border =
                        if (isSelected) {
                            BorderStroke(InkBorder.Hairline, scheme.primary.copy(alpha = InkBorder.OutlineSelected))
                        } else {
                            null
                        },
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = InkSpacing.X8),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) scheme.primary else scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
