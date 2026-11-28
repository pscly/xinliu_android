@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package cc.pscly.onememos.ui.feature.settings.hub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cc.pscly.onememos.domain.model.ThemeDescriptor
import cc.pscly.onememos.domain.model.ThemeMode
import cc.pscly.onememos.domain.settings.AccountSyncHealth
import cc.pscly.onememos.domain.settings.RecordEditingSettingsCommand
import cc.pscly.onememos.domain.settings.SectionSummaryState
import cc.pscly.onememos.domain.settings.SettingsCapabilityError
import cc.pscly.onememos.domain.settings.SettingsHubSnapshot
import cc.pscly.onememos.domain.settings.SummaryIssueKind
import cc.pscly.onememos.feature.settings.R
import cc.pscly.onememos.navigation.AboutAdvancedSettingsKey
import cc.pscly.onememos.navigation.AccountSyncSettingsKey
import cc.pscly.onememos.navigation.AppearanceInteractionSettingsKey
import cc.pscly.onememos.navigation.OneMemosNavKey
import cc.pscly.onememos.navigation.RecordEditingSettingsKey
import cc.pscly.onememos.navigation.ReminderCalendarSettingsKey
import cc.pscly.onememos.navigation.StorageOfflineSettingsKey
import cc.pscly.onememos.ui.component.InkCard
import cc.pscly.onememos.ui.component.InkHairlineDivider
import cc.pscly.onememos.ui.component.InkSectionHeader
import cc.pscly.onememos.ui.component.InkSettingsPage
import cc.pscly.onememos.ui.feature.settings.account.AccountSyncViewModel
import cc.pscly.onememos.ui.feature.settings.appearance.AppearanceInteractionUserIntent
import cc.pscly.onememos.ui.feature.settings.appearance.AppearanceInteractionViewModel
import cc.pscly.onememos.ui.feature.settings.record.RecordEditingViewModel
import cc.pscly.onememos.ui.theme.InkBorder
import cc.pscly.onememos.ui.theme.InkShape
import cc.pscly.onememos.ui.theme.InkSpacing
import cc.pscly.onememos.ui.theme.LocalInkDisabledColors
import androidx.compose.runtime.remember

/**
 * 方案 A：高频直达控件状态与回调（全部复用既有能力 ViewModel，不新增业务写入路径）。
 */
data class SettingsHubQuickControls(
    val themeMode: ThemeMode = ThemeMode.FOLLOW_SYSTEM,
    val themeDescriptor: ThemeDescriptor = ThemeDescriptor.WENMO_ZHUSHA,
    val overlayEnabled: Boolean = false,
    val appearanceControlsEnabled: Boolean = true,
    val autoInsertTimestamp: Boolean = true,
    val autoAppendLocation: Boolean = true,
    val recordControlsEnabled: Boolean = true,
    val accountHealth: AccountSyncHealth? = null,
    val accountBusy: Boolean = false,
    val onSelectThemeMode: (ThemeMode) -> Unit = {},
    val onSelectThemeDescriptor: (ThemeDescriptor) -> Unit = {},
    val onToggleOverlay: (Boolean) -> Unit = {},
    val onToggleAutoTimestamp: (Boolean) -> Unit = {},
    val onToggleAutoLocation: (Boolean) -> Unit = {},
    val onSyncNow: () -> Unit = {},
    val onOpenLogin: () -> Unit = {},
)

private data class HubRow(
    val titleRes: Int,
    val state: SectionSummaryState,
    val key: OneMemosNavKey,
    val testTag: String,
)

/**
 * 混合式设置主页（高频直达 + 低频收进紧凑分组卡）：
 * - 顶部：账号与同步状态卡（附一键「同步 / 登录」快捷按钮）；
 * - 外观与阅读：明暗模式 + 4 套风格预设直达切换，底部进入完整外观细节页；
 * - 记录与速记：自动时间戳 / 自动位置 / 悬浮速记 3 个高频开关直达，底部进入完整记录设置；
 * - 更多设置：提醒与日历、存储与离线、关于与高级合并为一张发丝分隔分组卡。
 */
@Composable
fun SettingsHubScreen(
    onOpen: (OneMemosNavKey) -> Unit,
    onOpenDrawer: (() -> Unit)? = null,
    viewModel: SettingsHubViewModel = hiltViewModel(),
    appearanceViewModel: AppearanceInteractionViewModel? = null,
    recordViewModel: RecordEditingViewModel? = null,
    accountViewModel: AccountSyncViewModel? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val appearanceState = appearanceViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val recordState = recordViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val accountState = accountViewModel?.uiState?.collectAsStateWithLifecycle()?.value

    val quickControls =
        if (appearanceViewModel != null || recordViewModel != null || accountViewModel != null) {
            val appearanceSnap = appearanceState?.snapshot
            val recordSnap = recordState?.snapshot
            val accountSnap = accountState?.snapshot
            SettingsHubQuickControls(
                themeMode = appearanceSnap?.themeMode ?: ThemeMode.FOLLOW_SYSTEM,
                themeDescriptor = appearanceSnap?.themeDescriptor ?: ThemeDescriptor.WENMO_ZHUSHA,
                overlayEnabled = appearanceSnap?.quickCaptureOverlayEnabled == true,
                appearanceControlsEnabled = appearanceState?.controlsEnabled == true,
                autoInsertTimestamp = recordSnap?.autoInsertTimestamp ?: true,
                autoAppendLocation = recordSnap?.autoAppendLocation ?: true,
                recordControlsEnabled = recordState != null && !recordState.isSubmitting && recordSnap != null,
                accountHealth = accountSnap?.health,
                accountBusy = accountSnap?.commandInFlight != null,
                onSelectThemeMode = { mode ->
                    appearanceViewModel?.onIntent(AppearanceInteractionUserIntent.SetThemeMode(mode))
                },
                onSelectThemeDescriptor = { desc ->
                    appearanceViewModel?.onIntent(AppearanceInteractionUserIntent.SetThemeDescriptor(desc))
                },
                onToggleOverlay = { enabled ->
                    appearanceViewModel?.onIntent(
                        AppearanceInteractionUserIntent.SetQuickCaptureOverlayEnabled(enabled),
                    )
                },
                onToggleAutoTimestamp = { enabled ->
                    recordViewModel?.submit(RecordEditingSettingsCommand.SetAutoInsertTimestamp(enabled))
                },
                onToggleAutoLocation = { enabled ->
                    recordViewModel?.submit(RecordEditingSettingsCommand.SetAutoAppendLocation(enabled))
                },
                onSyncNow = { accountViewModel?.syncNow() },
                onOpenLogin = { accountViewModel?.openLogin() },
            )
        } else {
            null
        }

    SettingsHubContent(
        snapshot = uiState.snapshot,
        onOpen = onOpen,
        onOpenDrawer = onOpenDrawer,
        quickControls = quickControls,
    )
}

@Composable
fun SettingsHubContent(
    snapshot: SettingsHubSnapshot?,
    onOpen: (OneMemosNavKey) -> Unit,
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    quickControls: SettingsHubQuickControls? = null,
) {
    val loading = SectionSummaryState.Loading
    val accountRow =
        HubRow(
            titleRes = R.string.settings_hub_section_account,
            state = snapshot?.accountSync ?: loading,
            key = AccountSyncSettingsKey,
            testTag = "settings_hub_row_account",
        )
    val appearanceRow =
        HubRow(
            titleRes = R.string.settings_hub_section_appearance,
            state = snapshot?.appearanceInteraction ?: loading,
            key = AppearanceInteractionSettingsKey,
            testTag = "settings_hub_row_appearance",
        )
    val recordRow =
        HubRow(
            titleRes = R.string.settings_hub_section_record,
            state = snapshot?.recordEditing ?: loading,
            key = RecordEditingSettingsKey,
            testTag = "settings_hub_row_record",
        )
    val moreRows =
        listOf(
            HubRow(
                titleRes = R.string.settings_hub_section_reminder,
                state = snapshot?.reminderCalendar ?: loading,
                key = ReminderCalendarSettingsKey,
                testTag = "settings_hub_row_reminder",
            ),
            HubRow(
                titleRes = R.string.settings_hub_section_storage,
                state = snapshot?.storageOffline ?: loading,
                key = StorageOfflineSettingsKey,
                testTag = "settings_hub_row_storage",
            ),
            HubRow(
                titleRes = R.string.settings_hub_section_about,
                state = snapshot?.aboutAdvanced ?: loading,
                key = AboutAdvancedSettingsKey,
                testTag = "settings_hub_row_about",
            ),
        )

    InkSettingsPage(
        title = stringResource(R.string.settings_hub_title),
        modifier = modifier.testTag("settings_hub_root"),
        titleTestTag = "settings_hub_title",
        listTestTag = "settings_hub_list",
        navigationIcon =
            if (onOpenDrawer != null) {
                {
                    IconButton(
                        onClick = onOpenDrawer,
                        modifier =
                            Modifier.sizeIn(
                                minWidth = InkSpacing.TouchTargetMin,
                                minHeight = InkSpacing.TouchTargetMin,
                            ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Menu,
                            contentDescription = "菜单",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            } else {
                null
            },
    ) {
        // 1. 顶部账号与同步状态卡（附一键同步/登录入口）
        AccountStatusCard(
            row = accountRow,
            quickControls = quickControls,
            onOpen = onOpen,
        )

        // 2. 外观与阅读（明暗 + 风格预设直达，底部进更多外观）
        InkSectionHeader(title = "外观与阅读")
        InkCard(
            contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.X12),
        ) {
            if (quickControls != null) {
                Column(verticalArrangement = Arrangement.spacedBy(InkSpacing.X10)) {
                    QuickGroupLabel("明暗模式")
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(InkSpacing.X8),
                        verticalArrangement = Arrangement.spacedBy(InkSpacing.X4),
                    ) {
                        HubModeOption.entries.forEach { option ->
                            HubChoicePill(
                                label = stringResource(option.labelRes),
                                selected = quickControls.themeMode == option.mode,
                                enabled = quickControls.appearanceControlsEnabled,
                                testTag = "settings_hub_quick_mode_${option.name.lowercase()}",
                                onClick = { quickControls.onSelectThemeMode(option.mode) },
                            )
                        }
                    }

                    QuickGroupLabel("风格预设")
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(InkSpacing.X8),
                    ) {
                        HubPresetOption.entries.chunked(2).forEach { rowPresets ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(InkSpacing.X8),
                            ) {
                                rowPresets.forEach { option ->
                                    HubChoicePill(
                                        label = stringResource(option.titleRes),
                                        selected = quickControls.themeDescriptor == option.descriptor,
                                        enabled = quickControls.appearanceControlsEnabled,
                                        testTag = "settings_hub_quick_preset_${option.name.lowercase()}",
                                        swatchColor = option.swatchColor,
                                        fillWidth = true,
                                        modifier = Modifier.weight(1f),
                                        onClick = { quickControls.onSelectThemeDescriptor(option.descriptor) },
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(InkSpacing.X10))
                InkHairlineDivider()
            }
            CompactNavRow(
                row = appearanceRow,
                subtitleOverride = if (quickControls != null) "字号、行距、质感、标签彩色与盖章时长" else null,
                onOpen = onOpen,
            )
        }

        // 3. 记录与速记（3 个高频开关直达，底部进更多记录设置）
        InkSectionHeader(title = "记录与速记")
        InkCard(
            contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.X6),
        ) {
            if (quickControls != null) {
                QuickSwitchRow(
                    title = stringResource(R.string.settings_record_auto_stamp_title),
                    subtitle = "新建随笔开头自动写入当前时间",
                    checked = quickControls.autoInsertTimestamp,
                    enabled = quickControls.recordControlsEnabled,
                    testTag = "settings_hub_quick_auto_stamp",
                    onCheckedChange = quickControls.onToggleAutoTimestamp,
                )
                InkHairlineDivider()
                QuickSwitchRow(
                    title = stringResource(R.string.settings_record_auto_location_title),
                    subtitle = "保存新建随笔时自动附带定位",
                    checked = quickControls.autoAppendLocation,
                    enabled = quickControls.recordControlsEnabled,
                    testTag = "settings_hub_quick_auto_location",
                    onCheckedChange = quickControls.onToggleAutoLocation,
                )
                InkHairlineDivider()
                QuickSwitchRow(
                    title = stringResource(R.string.settings_appearance_overlay_title),
                    subtitle = "在其他应用上层呼出纸墨悬浮速记",
                    checked = quickControls.overlayEnabled,
                    enabled = quickControls.appearanceControlsEnabled,
                    testTag = "settings_hub_quick_overlay",
                    onCheckedChange = quickControls.onToggleOverlay,
                )
                InkHairlineDivider()
            }
            CompactNavRow(
                row = recordRow,
                subtitleOverride = if (quickControls != null) "默认可见性、正则搜索、标签计数与时间格式" else null,
                onOpen = onOpen,
            )
        }

        // 4. 更多管理（低频能力页收进一张紧凑发丝分隔卡）
        InkSectionHeader(title = "更多设置")
        InkCard(
            contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.X4),
        ) {
            moreRows.forEachIndexed { index, row ->
                if (index > 0) {
                    InkHairlineDivider()
                }
                CompactNavRow(
                    row = row,
                    onOpen = onOpen,
                )
            }
        }
    }
}

@Composable
private fun AccountStatusCard(
    row: HubRow,
    quickControls: SettingsHubQuickControls?,
    onOpen: (OneMemosNavKey) -> Unit,
) {
    val title = stringResource(row.titleRes)
    val summaryLines = summaryLines(row.state)
    val issueText = issueText(row.state)
    val stateDesc = rowStateDescription(row.state, issueText)
    val contentDesc = buildRowContentDescription(title, issueText, summaryLines)

    val health = quickControls?.accountHealth
    val quickActionLabel =
        when (health) {
            null -> null
            AccountSyncHealth.Unbound,
            AccountSyncHealth.ConfiguredSignedOut,
            AccountSyncHealth.AuthenticationExpired,
            -> "去登录"
            is AccountSyncHealth.Healthy,
            is AccountSyncHealth.Failed,
            -> "立即同步"
            AccountSyncHealth.Syncing,
            AccountSyncHealth.Queued,
            is AccountSyncHealth.FullResyncRunning,
            -> "同步中"
            else -> null
        }
    val quickActionEnabled =
        quickControls != null &&
            !quickControls.accountBusy &&
            health !is AccountSyncHealth.Syncing &&
            health !is AccountSyncHealth.Queued &&
            health !is AccountSyncHealth.FullResyncRunning

    InkCard(
        onClick = { onOpen(row.key) },
        contentDescription = contentDesc,
        contentPadding =
            PaddingValues(
                horizontal = InkSpacing.CardPaddingH,
                vertical = InkSpacing.CardPaddingV,
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = InkSpacing.TouchTargetMin)
                .testTag(row.testTag)
                .semantics { stateDescription = stateDesc },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (issueText != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = InkSpacing.X4),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier =
                                Modifier
                                    .size(InkSpacing.X16)
                                    .padding(end = InkSpacing.X4),
                        )
                        Text(
                            text = issueText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("${row.testTag}_issue"),
                        )
                    }
                }
                summaryLines.forEachIndexed { i, line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = InkBorder.MetaMuted),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier =
                            Modifier
                                .padding(top = if (i == 0 && issueText == null) InkSpacing.X4 else 0.dp)
                                .testTag("${row.testTag}_summary_$i"),
                    )
                }
            }

            if (quickActionLabel != null && quickControls != null) {
                Spacer(modifier = Modifier.width(InkSpacing.X10))
                val isLogin =
                    health is AccountSyncHealth.Unbound ||
                        health is AccountSyncHealth.ConfiguredSignedOut ||
                        health is AccountSyncHealth.AuthenticationExpired
                Surface(
                    modifier =
                        Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minHeight = InkSpacing.TouchTargetMin)
                            .clickable(enabled = quickActionEnabled) {
                                if (isLogin) quickControls.onOpenLogin() else quickControls.onSyncNow()
                            }
                            .testTag("settings_hub_quick_account_action"),
                    shape = InkShape.Chip,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = InkBorder.ChipFillSelected),
                    border =
                        BorderStroke(
                            InkBorder.Hairline,
                            MaterialTheme.colorScheme.primary.copy(alpha = InkBorder.QuoteBar),
                        ),
                ) {
                    Row(
                        modifier =
                            Modifier.padding(
                                horizontal = InkSpacing.X12,
                                vertical = InkSpacing.X8,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(InkSpacing.X4),
                    ) {
                        if (!isLogin) {
                            Icon(
                                imageVector = Icons.Filled.Sync,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(InkSpacing.X16),
                            )
                        }
                        Text(
                            text = quickActionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = InkBorder.MetaMuted),
                    modifier = Modifier.size(InkSpacing.X20),
                )
            }
        }
    }
}

@Composable
private fun CompactNavRow(
    row: HubRow,
    onOpen: (OneMemosNavKey) -> Unit,
    subtitleOverride: String? = null,
) {
    val title = stringResource(row.titleRes)
    val summaryLines = summaryLines(row.state)
    val issueText = issueText(row.state)
    val stateDesc = rowStateDescription(row.state, issueText)
    val contentDesc = buildRowContentDescription(title, issueText, summaryLines)
    val interactionSource = remember { MutableInteractionSource() }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = InkSpacing.TouchTargetMin)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = { onOpen(row.key) },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = contentDesc
                    stateDescription = stateDesc
                    role = Role.Button
                }
                .testTag(row.testTag)
                .padding(vertical = InkSpacing.X10),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (issueText != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = InkSpacing.X2),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier =
                            Modifier
                                .size(InkSpacing.X14)
                                .padding(end = InkSpacing.X4),
                    )
                    Text(
                        text = issueText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("${row.testTag}_issue"),
                    )
                }
            }
            val displaySubtitle = subtitleOverride ?: summaryLines.joinToString(" · ")
            if (displaySubtitle.isNotBlank()) {
                Text(
                    text = displaySubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = InkBorder.MetaMuted),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .padding(top = InkSpacing.X2)
                            .testTag("${row.testTag}_summary_0"),
                )
            }
        }
        Spacer(modifier = Modifier.width(InkSpacing.X8))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = InkBorder.MetaMuted),
            modifier = Modifier.size(InkSpacing.X18),
        )
    }
}

@Composable
private fun QuickGroupLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun HubChoicePill(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    modifier: Modifier = Modifier,
    swatchColor: Color? = null,
    fillWidth: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val disabledColors = LocalInkDisabledColors.current
    val bgColor =
        when {
            !enabled -> disabledColors.container
            selected -> scheme.primary.copy(alpha = InkBorder.ChipFillSelected)
            else -> scheme.surfaceVariant.copy(alpha = 0.45f)
        }
    val fgColor =
        when {
            !enabled -> disabledColors.content
            selected -> scheme.primary
            else -> scheme.onSurface
        }
    val borderColor =
        when {
            !enabled -> disabledColors.content
            selected -> scheme.primary.copy(alpha = InkBorder.OutlineSelected)
            else -> scheme.outline.copy(alpha = InkBorder.CardOutlineScroll)
        }
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier =
            modifier
                .minimumInteractiveComponentSize()
                .defaultMinSize(minWidth = InkSpacing.TouchTargetMin, minHeight = InkSpacing.TouchTargetMin)
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics(mergeDescendants = true) {
                    this.selected = selected
                    role = Role.Button
                    if (!enabled) disabled()
                }
                .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
            shape = InkShape.Chip,
            color = bgColor,
            contentColor = fgColor,
            border = BorderStroke(InkBorder.Hairline, borderColor),
        ) {
            Row(
                modifier =
                    Modifier
                        .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                        .padding(horizontal = InkSpacing.ChipPaddingH, vertical = InkSpacing.ChipPaddingV),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement =
                    if (swatchColor != null) {
                        Arrangement.spacedBy(InkSpacing.X8, Alignment.Start)
                    } else {
                        Arrangement.Center
                    },
            ) {
                if (swatchColor != null) {
                    Box(
                        modifier =
                            Modifier
                                .size(InkSpacing.X10)
                                .clip(CircleShape)
                                .background(if (enabled) swatchColor else disabledColors.content),
                    )
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QuickSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = InkSpacing.TouchTargetMin)
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Switch,
                    onClick = { onCheckedChange(!checked) },
                )
                .semantics(mergeDescendants = true) {
                    role = Role.Switch
                    if (!enabled) disabled()
                }
                .testTag(testTag)
                .padding(vertical = InkSpacing.X8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = InkBorder.MetaMuted),
                modifier = Modifier.padding(top = InkSpacing.X2),
            )
        }
        Spacer(modifier = Modifier.width(InkSpacing.X12))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
        )
    }
}

private enum class HubModeOption(val mode: ThemeMode, val labelRes: Int) {
    FOLLOW_SYSTEM(ThemeMode.FOLLOW_SYSTEM, R.string.settings_appearance_mode_follow_system),
    LIGHT(ThemeMode.LIGHT, R.string.settings_appearance_mode_light),
    DARK(ThemeMode.DARK, R.string.settings_appearance_mode_dark),
}

private enum class HubPresetOption(
    val descriptor: ThemeDescriptor,
    val titleRes: Int,
    val swatchColor: Color,
) {
    WENMO_ZHUSHA(ThemeDescriptor.WENMO_ZHUSHA, R.string.settings_appearance_preset_wenmo_zhusha, Color(0xFFC84B31)),
    QINGJIAN_YUEBAI(ThemeDescriptor.QINGJIAN_YUEBAI, R.string.settings_appearance_preset_qingjian_yuebai, Color(0xFF4A6B7C)),
    YEHANG_DAILAN(ThemeDescriptor.YEHANG_DAILAN, R.string.settings_appearance_preset_yehang_dailan, Color(0xFF3E619B)),
    SAIBO_FLUOR(ThemeDescriptor.SAIBO_FLUOR, R.string.settings_appearance_preset_saibo_fluor, Color(0xFF00A896)),
}

@Composable
private fun rowStateDescription(
    state: SectionSummaryState,
    issueText: String?,
): String =
    when {
        issueText != null -> issueText
        state is SectionSummaryState.Loading -> stringResource(R.string.settings_hub_loading)
        state is SectionSummaryState.Error -> stringResource(R.string.settings_hub_error_generic)
        else -> stringResource(R.string.settings_hub_ready)
    }

@Composable
private fun buildRowContentDescription(
    title: String,
    issueText: String?,
    summaryLines: List<String>,
): String {
    val enterLabel = stringResource(R.string.settings_hub_enter)
    return buildString {
        append(title)
        if (issueText != null) {
            append("，")
            append(issueText)
        }
        summaryLines.forEach {
            append("，")
            append(it)
        }
        append("，")
        append(enterLabel)
    }
}

@Composable
private fun summaryLines(state: SectionSummaryState): List<String> {
    return when (state) {
        is SectionSummaryState.Loading -> listOf(stringResource(R.string.settings_hub_loading))
        is SectionSummaryState.Error -> listOf(mapError(state.error))
        is SectionSummaryState.Ready -> {
            val lines = mutableListOf<String>()
            lines.add(mapFact(state.primary.value))
            state.secondary?.let { lines.add(mapFact(it.value)) }
            lines.take(2)
        }
    }
}

@Composable
private fun issueText(state: SectionSummaryState): String? {
    val ready = state as? SectionSummaryState.Ready ?: return null
    val issue = ready.issue ?: return null
    return when (issue.kind) {
        SummaryIssueKind.AUTHENTICATION_EXPIRED ->
            stringResource(R.string.settings_hub_issue_auth_expired)
        SummaryIssueKind.LAST_SYNC_FAILED ->
            stringResource(R.string.settings_hub_issue_sync_failed)
        SummaryIssueKind.FULL_RESYNC_FAILED ->
            stringResource(R.string.settings_hub_issue_full_resync_failed)
        SummaryIssueKind.PERMISSION_REQUIRED ->
            stringResource(R.string.settings_hub_issue_permission)
        SummaryIssueKind.STORAGE_FAILURE ->
            stringResource(R.string.settings_hub_issue_storage)
        SummaryIssueKind.UPDATE_FAILURE ->
            stringResource(R.string.settings_hub_issue_update)
        SummaryIssueKind.DIAGNOSTICS_FAILURE ->
            stringResource(R.string.settings_hub_issue_diagnostics)
        SummaryIssueKind.PREFERENCE_READ_FAILURE ->
            stringResource(R.string.settings_hub_issue_preference)
    }
}

@Composable
private fun mapError(error: SettingsCapabilityError): String {
    return when (error) {
        SettingsCapabilityError.AuthenticationExpired ->
            stringResource(R.string.settings_hub_issue_auth_expired)
        SettingsCapabilityError.NetworkUnavailable ->
            stringResource(R.string.settings_hub_error_network)
        SettingsCapabilityError.PermissionDenied ->
            stringResource(R.string.settings_hub_issue_permission)
        SettingsCapabilityError.PlatformUnavailable ->
            stringResource(R.string.settings_hub_error_platform)
        SettingsCapabilityError.InvalidInput ->
            stringResource(R.string.settings_hub_error_generic)
        SettingsCapabilityError.AlreadyRunning ->
            stringResource(R.string.settings_hub_error_generic)
        SettingsCapabilityError.StorageFailure ->
            stringResource(R.string.settings_hub_issue_storage)
        is SettingsCapabilityError.Unknown ->
            stringResource(R.string.settings_hub_error_generic)
    }
}

@Composable
private fun mapFact(token: String): String {
    return when {
        token == "ACCOUNT_UNBOUND" -> stringResource(R.string.settings_hub_fact_account_unbound)
        token == "ACCOUNT_CONFIGURED_SIGNED_OUT" ->
            stringResource(R.string.settings_hub_fact_account_signed_out)
        token == "ACCOUNT_AUTH_EXPIRED" -> stringResource(R.string.settings_hub_fact_account_auth_expired)
        token == "ACCOUNT_FULL_RESYNC_FAILED" ->
            stringResource(R.string.settings_hub_fact_account_full_resync_failed)
        token == "ACCOUNT_LAST_SYNC_FAILED" ->
            stringResource(R.string.settings_hub_fact_account_sync_failed)
        token == "ACCOUNT_FULL_RESYNC_RUNNING" ->
            stringResource(R.string.settings_hub_fact_account_full_resync_running)
        token == "ACCOUNT_SYNCING" -> stringResource(R.string.settings_hub_fact_account_syncing)
        token == "ACCOUNT_QUEUED" -> stringResource(R.string.settings_hub_fact_account_queued)
        token == "ACCOUNT_HEALTHY" -> stringResource(R.string.settings_hub_fact_account_healthy)
        token.startsWith("LAST_SUCCESS_AT_") -> stringResource(R.string.settings_hub_fact_last_success)
        token == "VISIBILITY_PRIVATE" -> stringResource(R.string.settings_hub_fact_visibility_private)
        token == "VISIBILITY_PROTECTED" -> stringResource(R.string.settings_hub_fact_visibility_protected)
        token == "VISIBILITY_PUBLIC" -> stringResource(R.string.settings_hub_fact_visibility_public)
        token == "REGEX_ON" -> stringResource(R.string.settings_hub_fact_regex_on)
        token == "QUICK_INSERT_ON" -> stringResource(R.string.settings_hub_fact_quick_insert_on)
        token == "TAG_COUNTS_ON" -> stringResource(R.string.settings_hub_fact_tag_counts_on)
        token == "REMINDER_SMART" -> stringResource(R.string.settings_hub_fact_reminder_smart)
        token == "REMINDER_EXACT" -> stringResource(R.string.settings_hub_fact_reminder_exact)
        token == "CALENDAR_OFF" -> stringResource(R.string.settings_hub_fact_calendar_off)
        token == "CALENDAR_CONNECTED" -> stringResource(R.string.settings_hub_fact_calendar_connected)
        token == "CALENDAR_ENABLED_NO_TARGET" ->
            stringResource(R.string.settings_hub_fact_calendar_no_target)
        token == "PREFETCH_ON" -> stringResource(R.string.settings_hub_fact_prefetch_on)
        token == "PREFETCH_OFF" -> stringResource(R.string.settings_hub_fact_prefetch_off)
        token.startsWith("CACHE_LIMIT_MB_") -> {
            val mb = token.removePrefix("CACHE_LIMIT_MB_")
            stringResource(R.string.settings_hub_fact_cache_limit, mb)
        }
        token == "THEME_PAPER_INK" -> stringResource(R.string.settings_hub_fact_theme_paper_ink)
        token == "THEME_INDIGO" -> stringResource(R.string.settings_hub_fact_theme_indigo)
        token == "THEME_CYBER" -> stringResource(R.string.settings_hub_fact_theme_cyber)
        token == "MODE_FOLLOW_SYSTEM" -> stringResource(R.string.settings_hub_fact_mode_follow)
        token == "MODE_LIGHT" -> stringResource(R.string.settings_hub_fact_mode_light)
        token == "MODE_DARK" -> stringResource(R.string.settings_hub_fact_mode_dark)
        token.startsWith("VERSION_") -> {
            val v = token.removePrefix("VERSION_")
            stringResource(R.string.settings_hub_fact_version, v)
        }
        token == "UPDATE_IDLE" -> stringResource(R.string.settings_hub_fact_update_idle)
        token == "UPDATE_CHECKING" -> stringResource(R.string.settings_hub_fact_update_checking)
        token.startsWith("UPDATE_AVAILABLE_") -> {
            val v = token.removePrefix("UPDATE_AVAILABLE_")
            stringResource(R.string.settings_hub_fact_update_available, v)
        }
        token == "UPDATE_DOWNLOADING" -> stringResource(R.string.settings_hub_fact_update_downloading)
        token == "UPDATE_READY_TO_INSTALL" ->
            stringResource(R.string.settings_hub_fact_update_ready)
        token == "UPDATE_UP_TO_DATE" -> stringResource(R.string.settings_hub_fact_update_up_to_date)
        token == "UPDATE_ERROR" -> stringResource(R.string.settings_hub_fact_update_error)
        else -> token
    }
}
