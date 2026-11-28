@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package cc.pscly.onememos.ui.feature.settings.record

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cc.pscly.onememos.domain.model.MemoVisibility
import cc.pscly.onememos.domain.model.QuickInsertTimeFormat
import cc.pscly.onememos.domain.settings.RecordEditingSettingsCommand
import cc.pscly.onememos.domain.settings.RecordEditingSettingsSnapshot
import cc.pscly.onememos.domain.settings.SettingsCapabilityError
import cc.pscly.onememos.feature.settings.R
import cc.pscly.onememos.ui.component.InkCard
import cc.pscly.onememos.ui.component.InkHairlineDivider
import cc.pscly.onememos.ui.component.InkLoading
import cc.pscly.onememos.ui.component.InkSectionHeader
import cc.pscly.onememos.ui.component.InkSettingsPage
import cc.pscly.onememos.ui.theme.InkBorder
import cc.pscly.onememos.ui.theme.InkShape
import cc.pscly.onememos.ui.theme.InkSpacing
import cc.pscly.onememos.ui.theme.LocalInkDisabledColors

@Composable
fun RecordEditingScreen(
    onBack: () -> Unit,
    viewModel: RecordEditingViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    RecordEditingContent(
        uiState = uiState,
        onBack = onBack,
        onSubmit = viewModel::submit,
    )
}

@Composable
fun RecordEditingContent(
    uiState: RecordEditingUiState,
    onBack: () -> Unit,
    onSubmit: (RecordEditingSettingsCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    InkSettingsPage(
        title = stringResource(R.string.settings_record_title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.settings_record_back),
        backTestTag = "settings_record_back",
        modifier = modifier.testTag("settings_record_root"),
    ) {
        uiState.persistentError?.let { error ->
            PersistentError(error = error)
        }
        val snapshot = uiState.snapshot
        if (uiState.loading || snapshot == null) {
            LoadingContent()
        } else {
            RecordSettings(
                snapshot = snapshot,
                writesEnabled = !uiState.isSubmitting,
                onSubmit = onSubmit,
            )
        }
    }
}

@Composable
private fun LoadingContent() {
    InkLoading(message = stringResource(R.string.settings_record_loading))
}

@Composable
private fun PersistentError(error: SettingsCapabilityError) {
    val errorText = errorText(error)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("settings_record_error")
                .semantics {
                    stateDescription = errorText
                    liveRegion = LiveRegionMode.Assertive
                },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(end = InkSpacing.X8),
        )
        Text(
            text = errorText,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun RecordSettings(
    snapshot: RecordEditingSettingsSnapshot,
    writesEnabled: Boolean,
    onSubmit: (RecordEditingSettingsCommand) -> Unit,
) {
    InkSectionHeader(title = "可见性与检索")
    VisibilitySettings(
        snapshot = snapshot,
        enabled = writesEnabled,
        onSubmit = onSubmit,
    )
    InkCard(
        contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.X8),
    ) {
        SwitchSettingHeader(
            title = stringResource(R.string.settings_record_regex_title),
            description = stringResource(R.string.settings_record_regex_description),
            checked = snapshot.regexSearchEnabled,
            enabled = writesEnabled,
            testTag = "settings_record_regex",
            onCheckedChange = {
                onSubmit(RecordEditingSettingsCommand.SetRegexSearchEnabled(it))
            },
        )
        Spacer(modifier = Modifier.height(InkSpacing.X8))
        InkHairlineDivider()
        Spacer(modifier = Modifier.height(InkSpacing.X8))
        SwitchSettingHeader(
            title = stringResource(R.string.settings_record_tag_counts_title),
            description = stringResource(R.string.settings_record_tag_counts_description),
            checked = snapshot.showTagCounts,
            enabled = writesEnabled,
            testTag = "settings_record_tag_counts",
            onCheckedChange = {
                onSubmit(RecordEditingSettingsCommand.SetShowTagCounts(it))
            },
        )
    }

    InkSectionHeader(title = "落笔与时间戳")
    val context = LocalContext.current
    InkCard(
        contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.X8),
    ) {
        SwitchSettingHeader(
            title = stringResource(R.string.settings_record_auto_stamp_title),
            description = stringResource(R.string.settings_record_auto_stamp_description),
            checked = snapshot.autoInsertTimestamp,
            enabled = writesEnabled,
            testTag = "settings_record_auto_stamp",
            onCheckedChange = {
                onSubmit(RecordEditingSettingsCommand.SetAutoInsertTimestamp(it))
            },
        )
        Spacer(modifier = Modifier.height(InkSpacing.X8))
        InkHairlineDivider()
        Spacer(modifier = Modifier.height(InkSpacing.X8))
        SwitchSettingHeader(
            title = stringResource(R.string.settings_record_auto_location_title),
            description = stringResource(R.string.settings_record_auto_location_description),
            checked = snapshot.autoAppendLocation,
            enabled = writesEnabled,
            testTag = "settings_record_auto_location",
            onCheckedChange = { enabled ->
                onSubmit(RecordEditingSettingsCommand.SetAutoAppendLocation(enabled))
                // 打开开关时顺手申请定位权限；用户拒绝也不影响保存（保存时会跳过位置）。
                if (enabled) ensureLocationPermission(context)
            },
        )
        Spacer(modifier = Modifier.height(InkSpacing.X8))
        InkHairlineDivider()
        Spacer(modifier = Modifier.height(InkSpacing.X8))
        QuickInsertSectionBody(
            snapshot = snapshot,
            enabled = writesEnabled,
            onSubmit = onSubmit,
        )
    }
}

@Composable
private fun VisibilitySettings(
    snapshot: RecordEditingSettingsSnapshot,
    enabled: Boolean,
    onSubmit: (RecordEditingSettingsCommand) -> Unit,
) {
    InkCard {
        SectionTitle(
            title = stringResource(R.string.settings_record_visibility_title),
            description = stringResource(R.string.settings_record_visibility_description),
        )
        Spacer(modifier = Modifier.height(InkSpacing.X10))
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(InkSpacing.X8),
            verticalArrangement = Arrangement.spacedBy(InkSpacing.X4),
        ) {
            VisibilityOption(
                label = stringResource(R.string.settings_record_visibility_private),
                selected = snapshot.defaultVisibility == MemoVisibility.PRIVATE,
                enabled = enabled,
                testTag = "settings_record_visibility_private",
                onClick = {
                    onSubmit(RecordEditingSettingsCommand.SetDefaultVisibility(MemoVisibility.PRIVATE))
                },
            )
            VisibilityOption(
                label = stringResource(R.string.settings_record_visibility_protected),
                selected = snapshot.defaultVisibility == MemoVisibility.PROTECTED,
                enabled = enabled,
                testTag = "settings_record_visibility_protected",
                onClick = {
                    onSubmit(RecordEditingSettingsCommand.SetDefaultVisibility(MemoVisibility.PROTECTED))
                },
            )
            VisibilityOption(
                label = stringResource(R.string.settings_record_visibility_public),
                selected = snapshot.defaultVisibility == MemoVisibility.PUBLIC,
                enabled = enabled,
                testTag = "settings_record_visibility_public",
                onClick = {
                    onSubmit(RecordEditingSettingsCommand.SetDefaultVisibility(MemoVisibility.PUBLIC))
                },
            )
        }
    }
}

@Composable
private fun VisibilityOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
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

    Box(
        modifier =
            Modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .minimumInteractiveComponentSize()
                .defaultMinSize(minWidth = InkSpacing.TouchTargetMin, minHeight = InkSpacing.TouchTargetMin)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                )
                .testTag(testTag),
        contentAlignment = if (fillWidth) Alignment.CenterStart else Alignment.Center,
    ) {
        Surface(
            modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
            shape = InkShape.Chip,
            color = bgColor,
            contentColor = fgColor,
            border = BorderStroke(InkBorder.Hairline, borderColor),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                modifier =
                    Modifier
                        .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                        .padding(horizontal = InkSpacing.ChipPaddingH, vertical = InkSpacing.ChipPaddingV),
            )
        }
    }
}

@Composable
private fun QuickInsertSectionBody(
    snapshot: RecordEditingSettingsSnapshot,
    enabled: Boolean,
    onSubmit: (RecordEditingSettingsCommand) -> Unit,
) {
    SwitchSettingHeader(
        title = stringResource(R.string.settings_record_quick_insert_title),
        description = stringResource(R.string.settings_record_quick_insert_description),
        checked = snapshot.quickInsertTimeEnabled,
        enabled = enabled,
        testTag = "settings_record_quick_insert",
        onCheckedChange = {
            onSubmit(RecordEditingSettingsCommand.SetQuickInsertTimeEnabled(it))
        },
    )
    Text(
        text = stringResource(R.string.settings_record_format_title),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = InkSpacing.X10, bottom = InkSpacing.X4),
    )
    Column(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(InkSpacing.X8),
    ) {
        TimeFormatOption(
            label = stringResource(R.string.settings_record_format_full),
            selected = snapshot.quickInsertTimeFormat == QuickInsertTimeFormat.FULL_DATETIME,
            enabled = enabled,
            testTag = "settings_record_format_full",
            onClick = {
                onSubmit(
                    RecordEditingSettingsCommand.SetQuickInsertTimeFormat(
                        QuickInsertTimeFormat.FULL_DATETIME,
                    ),
                )
            },
        )
        TimeFormatOption(
            label = stringResource(R.string.settings_record_format_time),
            selected = snapshot.quickInsertTimeFormat == QuickInsertTimeFormat.TIME_ONLY,
            enabled = enabled,
            testTag = "settings_record_format_time",
            onClick = {
                onSubmit(
                    RecordEditingSettingsCommand.SetQuickInsertTimeFormat(
                        QuickInsertTimeFormat.TIME_ONLY,
                    ),
                )
            },
        )
    }
}

@Composable
private fun SwitchSettingHeader(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    val largeFont = LocalDensity.current.fontScale >= 1.5f
    if (largeFont) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SectionTitle(
                title = title,
                description = description,
            )
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                modifier =
                    Modifier
                        .align(Alignment.End)
                        .padding(top = InkSpacing.X8)
                        .heightIn(min = InkSpacing.TouchTargetMin)
                        .testTag(testTag),
            )
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionTitle(
                title = title,
                description = description,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                modifier =
                    Modifier
                        .padding(start = InkSpacing.X12)
                        .heightIn(min = InkSpacing.TouchTargetMin)
                        .testTag(testTag),
            )
        }
    }
}

@Composable
private fun TimeFormatOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    VisibilityOption(
        label = label,
        selected = selected,
        enabled = enabled,
        testTag = testTag,
        fillWidth = true,
        onClick = onClick,
    )
}

@Composable
private fun SectionTitle(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = InkSpacing.X2),
        )
    }
}

@Composable
private fun errorText(error: SettingsCapabilityError): String =
    when (error) {
        SettingsCapabilityError.AuthenticationExpired ->
            stringResource(R.string.settings_record_error_authentication)
        SettingsCapabilityError.NetworkUnavailable ->
            stringResource(R.string.settings_record_error_network)
        SettingsCapabilityError.PermissionDenied ->
            stringResource(R.string.settings_record_error_permission)
        SettingsCapabilityError.PlatformUnavailable ->
            stringResource(R.string.settings_record_error_platform)
        SettingsCapabilityError.InvalidInput ->
            stringResource(R.string.settings_record_error_input)
        SettingsCapabilityError.AlreadyRunning ->
            stringResource(R.string.settings_record_error_running)
        SettingsCapabilityError.StorageFailure ->
            stringResource(R.string.settings_record_error_storage)
        is SettingsCapabilityError.Unknown ->
            stringResource(R.string.settings_record_error_unknown)
    }

/**
 * 打开“自动添加位置”开关时顺手申请定位权限。
 *
 * 约定：
 * - 已授权、或拿不到 Activity（Compose 预览/单元测试）时静默返回；
 * - 用户拒绝时不额外打扰：保存路径检测不到定位就跳过位置，不影响笔记保存。
 */
private fun ensureLocationPermission(context: Context) {
    val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED) return
    val activity = context.findActivity() ?: return
    runCatching {
        activity.requestPermissions(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
            REQUEST_CODE_LOCATION_PERMISSION,
        )
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

private const val REQUEST_CODE_LOCATION_PERMISSION = 0x1A0C
