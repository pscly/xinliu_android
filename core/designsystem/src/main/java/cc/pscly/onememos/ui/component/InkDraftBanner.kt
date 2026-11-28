package cc.pscly.onememos.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import cc.pscly.onememos.ui.theme.InkBorder
import cc.pscly.onememos.ui.theme.InkShape
import cc.pscly.onememos.ui.theme.InkSpacing

/**
 * 极速记录共用草稿条（普通页与悬浮窗复用）：
 * 左侧朱砂细竖标 + 安静提示 + 一眼可见的「恢复草稿」与「清空」操作。
 */
@Composable
fun InkDraftBanner(
    onRestoreDraft: () -> Unit,
    onClearDraft: () -> Unit,
    modifier: Modifier = Modifier,
    message: String = "有草稿，可恢复",
    restoreLabel: String = "恢复草稿",
    clearLabel: String = "清空",
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
        shape = InkShape.Chip,
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.07f),
        border = BorderStroke(InkBorder.Hairline, MaterialTheme.colorScheme.primary.copy(alpha = InkBorder.QuoteBar)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InkSpacing.X12, vertical = InkSpacing.X8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier =
                        Modifier
                            .width(InkSpacing.QuoteBarWidth)
                            .height(InkSpacing.X18)
                            .clip(InkShape.QuoteBar)
                            .background(MaterialTheme.colorScheme.primary),
                )
                Spacer(modifier = Modifier.width(InkSpacing.X8))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = restoreLabel,
                    modifier =
                        Modifier
                            .clip(InkShape.Tag)
                            .clickable(onClick = onRestoreDraft)
                            .padding(horizontal = InkSpacing.X8, vertical = InkSpacing.X6),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(InkSpacing.X2))
                Text(
                    text = clearLabel,
                    modifier =
                        Modifier
                            .clip(InkShape.Tag)
                            .clickable(onClick = onClearDraft)
                            .padding(horizontal = InkSpacing.X8, vertical = InkSpacing.X6),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
