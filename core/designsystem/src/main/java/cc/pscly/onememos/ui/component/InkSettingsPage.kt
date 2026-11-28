package cc.pscly.onememos.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import cc.pscly.onememos.ui.theme.InkSpacing

/**
 * 纸墨设置页统一容器：
 * - 使用纯净草白/墨灰底纸（不再把卡片叠在信纸横线上，消除视觉冲突）；
 * - 内置 statusBarsPadding + navigationBarsPadding，适配 Android 16 edge-to-edge；
 * - 宽屏居中并限制最大宽度 [InkSpacing.ContentMaxWidth]（720dp）；
 * - 标题与返回/菜单入口随正文同一纵向滚动画布（大字体/小屏更舒展，且兼容无障碍滚动定位）。
 */
@Composable
fun InkSettingsPage(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    backContentDescription: String = "返回",
    backTestTag: String? = null,
    titleTestTag: String? = null,
    headerTestTag: String? = null,
    listTestTag: String? = null,
    navigationIcon: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        val contentMax = maxWidth.coerceAtMost(InkSpacing.ContentMaxWidth)
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier =
                    Modifier
                        .widthIn(max = contentMax)
                        .fillMaxWidth()
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .verticalScroll(scroll)
                        .then(if (listTestTag != null) Modifier.testTag(listTestTag) else Modifier)
                        .padding(
                            horizontal = InkSpacing.X16,
                            vertical = InkSpacing.X12,
                        ),
                verticalArrangement = Arrangement.spacedBy(InkSpacing.X12),
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .then(if (headerTestTag != null) Modifier.testTag(headerTestTag) else Modifier),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (navigationIcon != null) {
                            navigationIcon()
                            Spacer(modifier = Modifier.width(InkSpacing.X4))
                        } else if (onBack != null) {
                            IconButton(
                                onClick = onBack,
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = InkSpacing.TouchTargetMin, minHeight = InkSpacing.TouchTargetMin)
                                        .then(if (backTestTag != null) Modifier.testTag(backTestTag) else Modifier),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = backContentDescription,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Spacer(modifier = Modifier.width(InkSpacing.X4))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .then(if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier),
                            )
                            if (!subtitle.isNullOrBlank()) {
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = InkSpacing.X2),
                                )
                            }
                        }
                    }
                    InkHairlineDivider(modifier = Modifier.padding(top = InkSpacing.X8))
                }

                content()
            }
        }
    }
}
