package cc.pscly.onememos.ui.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import cc.pscly.onememos.ui.theme.InkBorder
import cc.pscly.onememos.ui.theme.InkSpacing
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter as JavaDateTimeFormatter
import java.util.Locale

/**
 * 日期分组书眉：克制的单行中式日期锚点 + 右侧延展淡墨细线。
 *
 * 把首屏纵向空间让给随笔正文，同时在今天/昨天/同一年/跨年之间给出清晰的日历节奏。
 */
@Composable
fun DateHeader(
    dateKey: String, // yyyy-MM-dd
    epochMillis: Long,
    modifier: Modifier = Modifier,
) {
    val label = remember(dateKey, epochMillis) { formatEditorialChineseDate(epochMillis) }

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(
                    top = InkSpacing.DateHeaderTopPad,
                    bottom = InkSpacing.DateHeaderBottomPad,
                ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(InkSpacing.X4)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = InkBorder.OutlineStrong)),
        )
        Spacer(modifier = Modifier.width(InkSpacing.X8))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.width(InkSpacing.X10))
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .height(InkBorder.Hairline)
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = InkBorder.OutlineSoft)),
        )
    }
}

private val monthDayWeekFormatter: JavaDateTimeFormatter =
    JavaDateTimeFormatter.ofPattern("M月d日 E", Locale.CHINA)

private val fullYearDateFormatter: JavaDateTimeFormatter =
    JavaDateTimeFormatter.ofPattern("yyyy年M月d日 E", Locale.CHINA)

private fun formatEditorialChineseDate(epochMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    val shortText = monthDayWeekFormatter.format(date)
    return when {
        date == today -> "今天 · $shortText"
        date == today.minusDays(1) -> "昨天 · $shortText"
        date.year == today.year -> shortText
        else -> fullYearDateFormatter.format(date)
    }
}
