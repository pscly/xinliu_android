package cc.pscly.onememos.ui.component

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import cc.pscly.onememos.ui.theme.InkBorder
import cc.pscly.onememos.ui.theme.InkSpacing

/**
 * 书眉式分组标题：朱砂小墨点 + 克制标题 + 右侧延展淡墨细线。
 *
 * 与首页 [DateHeader] 同源视觉语言，供设置页、待办分组、个人中心等页面复用，
 * 让全应用所有分区共享同一套中文纸墨秩序。
 */
@Composable
fun InkSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(
                    top = InkSpacing.X8,
                    bottom = InkSpacing.X2,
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
            text = title,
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

/** 纸墨发丝分隔线：用于分组卡片内各设置行之间的安静隔断。 */
@Composable
fun InkHairlineDivider(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(InkBorder.Hairline)
                .background(MaterialTheme.colorScheme.outline.copy(alpha = InkBorder.OutlineSoft)),
    )
}
