package cc.pscly.onememos.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import cc.pscly.onememos.ui.theme.InkBorder
import cc.pscly.onememos.ui.theme.InkSpacing

/**
 * 纸墨底部工具带（编辑器 / 极速记录共用）：
 * - 顶部发丝墨线分隔，底色与纸面自然衔接，无投影堆叠；
 * - 左侧承载轻量单手工具（标签 `#`、时间 `时`、图片、字数等）；
 * - 右侧固定主操作位（如朱砂「录」印章），键盘弹出时单手拇指易达。
 */
@Composable
fun InkEditorToolbar(
    modifier: Modifier = Modifier,
    leadingActions: @Composable RowScope.() -> Unit,
    trailingAction: @Composable (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(InkBorder.Hairline)
                        .background(MaterialTheme.colorScheme.outline.copy(alpha = InkBorder.OutlineSoft)),
            )
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = InkSpacing.SealButtonSize)
                        .padding(
                            horizontal = InkSpacing.EditorToolbarPadH,
                            vertical = InkSpacing.EditorToolbarPadV,
                        ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(InkSpacing.X4),
            ) {
                leadingActions()
                Spacer(modifier = Modifier.weight(1f))
                if (trailingAction != null) {
                    trailingAction()
                }
            }
        }
    }
}
