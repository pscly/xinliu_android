@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package cc.pscly.onememos.ui.feature.settings.appearance

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cc.pscly.onememos.domain.model.ReadingFontScale
import cc.pscly.onememos.domain.model.ReadingLineHeight
import cc.pscly.onememos.domain.model.ThemeDensity
import cc.pscly.onememos.domain.model.ThemeDescriptor
import cc.pscly.onememos.domain.model.ThemeFontFamily
import cc.pscly.onememos.domain.model.ThemeMode
import cc.pscly.onememos.domain.model.ThemePalette
import cc.pscly.onememos.domain.model.ThemeTexture
import cc.pscly.onememos.domain.settings.AppearanceInteractionSettingsSnapshot
import cc.pscly.onememos.domain.settings.SettingsCapabilityError
import cc.pscly.onememos.feature.settings.R
import cc.pscly.onememos.ui.accessibility.PaperInkFocusIndicator
import cc.pscly.onememos.ui.accessibility.ReducedMotion
import cc.pscly.onememos.ui.component.InkCard
import cc.pscly.onememos.ui.component.InkHairlineDivider
import cc.pscly.onememos.ui.component.InkSectionHeader
import cc.pscly.onememos.ui.component.InkSettingsPage
import cc.pscly.onememos.ui.theme.InkBorder
import cc.pscly.onememos.ui.theme.InkShape
import cc.pscly.onememos.ui.theme.InkSpacing
import cc.pscly.onememos.ui.theme.LocalInkDisabledColors
import kotlin.math.roundToInt

internal fun appearanceInk(colors: ColorScheme) = colors.onSurface

@Composable
fun AppearanceInteractionScreen(
    onBack: (() -> Unit)? = null,
    viewModel: AppearanceInteractionViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    AppearanceInteractionContent(uiState, viewModel::onIntent, onBack = onBack)
}

@Composable
fun AppearanceInteractionContent(
    uiState: AppearanceInteractionUiState,
    onIntent: (AppearanceInteractionUserIntent) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    val motionDescription =
        stringResource(
            if (ReducedMotion.current) {
                R.string.settings_appearance_reduced_motion_on
            } else {
                R.string.settings_appearance_reduced_motion_off
            },
        )
    InkSettingsPage(
        title = stringResource(R.string.settings_appearance_title),
        subtitle = stringResource(R.string.settings_appearance_description),
        onBack = onBack,
        listTestTag = "settings_appearance_list",
        modifier =
            modifier
                .semantics { stateDescription = motionDescription }
                .testTag("settings_appearance_root"),
    ) {
        AppearanceBody(uiState, onIntent)
    }
}

@Composable
private fun AppearanceBody(
    uiState: AppearanceInteractionUiState,
    onIntent: (AppearanceInteractionUserIntent) -> Unit,
) {
    uiState.persistentError?.let { error ->
        Text(
            errorText(error),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    val snapshot =
        uiState.snapshot ?: run {
            Text(stringResource(R.string.settings_appearance_loading), style = MaterialTheme.typography.bodyLarge)
            return
        }
    PresetSection(snapshot, uiState.controlsEnabled, onIntent)
    ModeSection(snapshot, uiState.controlsEnabled, onIntent)
    ReadingSection(snapshot, uiState.controlsEnabled, onIntent)
    InteractionSwitchesSection(snapshot, uiState.controlsEnabled, onIntent)
    DurationSection(snapshot.sealStampDurationMs, uiState.controlsEnabled, onIntent)
    AdvancedSection(snapshot, uiState.controlsEnabled, onIntent)
}

@Composable
private fun PresetSection(
    snapshot: AppearanceInteractionSettingsSnapshot,
    enabled: Boolean,
    onIntent: (AppearanceInteractionUserIntent) -> Unit,
) {
    InkSectionHeader(title = stringResource(R.string.settings_appearance_preset_title))
    Column(verticalArrangement = Arrangement.spacedBy(InkSpacing.X8)) {
        FactoryPresetOption.entries.forEach { option ->
            val selected = snapshot.themeDescriptor == option.descriptor
            PresetChoiceCard(
                title = stringResource(option.titleRes),
                subtitle = stringResource(option.subtitleRes),
                selected = selected,
                enabled = enabled,
                testTag = option.testTag,
                onClick = {
                    onIntent(AppearanceInteractionUserIntent.SetThemeDescriptor(option.descriptor))
                },
            )
        }
    }
}

@Composable
private fun ModeSection(
    snapshot: AppearanceInteractionSettingsSnapshot,
    enabled: Boolean,
    onIntent: (AppearanceInteractionUserIntent) -> Unit,
) {
    InkSectionHeader(title = stringResource(R.string.settings_appearance_mode_title))
    InkCard(
        contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.X12),
    ) {
        ChoiceChipFlow {
            ModeOption.entries.forEach { option ->
                ChoicePill(
                    title = stringResource(option.labelRes),
                    selected = snapshot.themeMode == option.mode,
                    enabled = enabled,
                    testTag = option.testTag,
                    onClick = { onIntent(AppearanceInteractionUserIntent.SetThemeMode(option.mode)) },
                )
            }
        }
    }
}

@Composable
private fun ReadingSection(
    snapshot: AppearanceInteractionSettingsSnapshot,
    enabled: Boolean,
    onIntent: (AppearanceInteractionUserIntent) -> Unit,
) {
    InkSectionHeader(title = stringResource(R.string.settings_appearance_reading_title))
    InkCard(
        contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.CardPaddingV),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(InkSpacing.X10)) {
            GroupSubLabel(stringResource(R.string.settings_appearance_reading_font_title))
            ChoiceChipFlow {
                ReadingFontOption.entries.forEach { option ->
                    ChoicePill(
                        title = stringResource(option.labelRes),
                        selected = snapshot.readingFontScale == option.scale,
                        enabled = enabled,
                        testTag = option.testTag,
                        onClick = {
                            onIntent(AppearanceInteractionUserIntent.SetReadingFontScale(option.scale))
                        },
                    )
                }
            }

            InkHairlineDivider()

            GroupSubLabel(stringResource(R.string.settings_appearance_reading_line_title))
            ChoiceChipFlow {
                ReadingLineOption.entries.forEach { option ->
                    ChoicePill(
                        title = stringResource(option.labelRes),
                        selected = snapshot.lineHeight == option.lineHeight,
                        enabled = enabled,
                        testTag = option.testTag,
                        onClick = {
                            onIntent(
                                AppearanceInteractionUserIntent.SetReadingLineHeight(option.lineHeight),
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun InteractionSwitchesSection(
    snapshot: AppearanceInteractionSettingsSnapshot,
    enabled: Boolean,
    onIntent: (AppearanceInteractionUserIntent) -> Unit,
) {
    InkSectionHeader(title = "交互与显示")
    InkCard(
        contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.X6),
    ) {
        AppearanceSwitchRow(
            title = stringResource(R.string.settings_appearance_tag_color_title),
            description = stringResource(R.string.settings_appearance_tag_color_description),
            checked = snapshot.tagChipColorful,
            enabled = enabled,
            semanticsRes = R.string.settings_appearance_tag_color_semantics,
            testTag = "settings_appearance_tag_color",
            onToggle = { onIntent(AppearanceInteractionUserIntent.SetTagChipColorful(!snapshot.tagChipColorful)) },
        )
        InkHairlineDivider()
        AppearanceSwitchRow(
            title = stringResource(R.string.settings_appearance_list_md_title),
            description = stringResource(R.string.settings_appearance_list_md_description),
            checked = snapshot.listMarkdownImmediateLoad,
            enabled = enabled,
            semanticsRes = R.string.settings_appearance_list_md_semantics,
            testTag = "settings_appearance_list_md",
            onToggle = {
                onIntent(
                    AppearanceInteractionUserIntent.SetListMarkdownImmediateLoad(
                        !snapshot.listMarkdownImmediateLoad,
                    ),
                )
            },
        )
        InkHairlineDivider()
        AppearanceSwitchRow(
            title = stringResource(R.string.settings_appearance_overlay_title),
            description = stringResource(R.string.settings_appearance_overlay_description),
            checked = snapshot.quickCaptureOverlayEnabled,
            enabled = enabled,
            semanticsRes = R.string.settings_appearance_overlay_semantics,
            testTag = "settings_appearance_overlay",
            onToggle = {
                onIntent(
                    AppearanceInteractionUserIntent.SetQuickCaptureOverlayEnabled(
                        !snapshot.quickCaptureOverlayEnabled,
                    ),
                )
            },
        )
    }
}

@Composable
private fun AppearanceSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    semanticsRes: Int,
    testTag: String,
    onToggle: () -> Unit,
) {
    val status =
        stringResource(
            if (checked) R.string.settings_appearance_enabled else R.string.settings_appearance_disabled,
        )
    val contentDesc = stringResource(semanticsRes, status)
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
                    onClick = onToggle,
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = contentDesc
                    stateDescription = status
                    if (!enabled) disabled()
                }
                .testTag(testTag)
                .padding(vertical = InkSpacing.X10),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(InkSpacing.X8),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = appearanceInk(MaterialTheme.colorScheme),
                )
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (checked) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = InkBorder.MetaMuted)
                        },
                )
            }
            Spacer(modifier = Modifier.height(InkSpacing.X2))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
private fun DurationSection(
    persistedValue: Int,
    enabled: Boolean,
    onIntent: (AppearanceInteractionUserIntent) -> Unit,
) {
    var sliderValue by remember(persistedValue) {
        mutableFloatStateOf(persistedValue.coerceIn(DURATION_MIN_MS, DURATION_MAX_MS).toFloat())
    }
    val value = sliderValue.roundToInt()
    val valueText = stringResource(R.string.settings_appearance_duration_value, value)
    val semantics = stringResource(R.string.settings_appearance_duration_semantics, value)
    val ink = appearanceInk(MaterialTheme.colorScheme)
    InkCard(
        contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.CardPaddingV),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_appearance_duration_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = ink,
            )
            Text(
                text = valueText,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = InkSpacing.TouchTargetMin)
                    .semantics(mergeDescendants = true) {
                        contentDescription = semantics
                        stateDescription = valueText
                        progressBarRangeInfo =
                            ProgressBarRangeInfo(
                                sliderValue,
                                DURATION_MIN_MS.toFloat()..DURATION_MAX_MS.toFloat(),
                            )
                        if (!enabled) disabled()
                    }
                    .testTag("settings_appearance_duration_slider"),
            contentAlignment = Alignment.Center,
        ) {
            Slider(
                value = sliderValue,
                onValueChange = { sliderValue = it.roundToInt().toFloat() },
                onValueChangeFinished = {
                    if (value != persistedValue) {
                        onIntent(AppearanceInteractionUserIntent.SetSealStampDurationMs(value))
                    }
                },
                enabled = enabled,
                valueRange = DURATION_MIN_MS.toFloat()..DURATION_MAX_MS.toFloat(),
                colors =
                    SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun AdvancedSection(
    snapshot: AppearanceInteractionSettingsSnapshot,
    enabled: Boolean,
    onIntent: (AppearanceInteractionUserIntent) -> Unit,
) {
    val descriptor = snapshot.themeDescriptor
    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    InkSectionHeader(title = stringResource(R.string.settings_appearance_advanced_title))
    InkCard(
        contentPadding = PaddingValues(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.CardPaddingV),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(InkSpacing.X10)) {
            GroupSubLabel(stringResource(R.string.settings_appearance_palette_title))
            ChoiceChipFlow {
                AdvancedPaletteOption.entries
                    .filter { it.palette != ThemePalette.DYNAMIC || dynamicSupported }
                    .forEach { option ->
                        ChoicePill(
                            title = stringResource(option.labelRes),
                            selected = descriptor.palette == option.palette,
                            enabled = enabled,
                            testTag = option.testTag,
                            onClick = {
                                onIntent(
                                    AppearanceInteractionUserIntent.SetThemeDescriptor(
                                        descriptor.copy(palette = option.palette),
                                    ),
                                )
                            },
                        )
                    }
            }

            InkHairlineDivider()

            GroupSubLabel(stringResource(R.string.settings_appearance_texture_title))
            ChoiceChipFlow {
                TextureOption.entries.forEach { option ->
                    ChoicePill(
                        title = stringResource(option.labelRes),
                        selected = descriptor.texture == option.texture,
                        enabled = enabled,
                        testTag = option.testTag,
                        onClick = {
                            onIntent(
                                AppearanceInteractionUserIntent.SetThemeDescriptor(
                                    descriptor.copy(texture = option.texture),
                                ),
                            )
                        },
                    )
                }
            }

            InkHairlineDivider()

            GroupSubLabel(stringResource(R.string.settings_appearance_density_title))
            ChoiceChipFlow {
                DensityOption.entries.forEach { option ->
                    ChoicePill(
                        title = stringResource(option.labelRes),
                        selected = descriptor.density == option.density,
                        enabled = enabled,
                        testTag = option.testTag,
                        onClick = {
                            onIntent(
                                AppearanceInteractionUserIntent.SetThemeDescriptor(
                                    descriptor.copy(density = option.density),
                                ),
                            )
                        },
                    )
                }
            }

            InkHairlineDivider()

            GroupSubLabel(stringResource(R.string.settings_appearance_font_title))
            ChoiceChipFlow {
                FontOption.entries.forEach { option ->
                    ChoicePill(
                        title = stringResource(option.labelRes),
                        selected = descriptor.fontFamily == option.fontFamily,
                        enabled = enabled,
                        testTag = option.testTag,
                        onClick = {
                            onIntent(
                                AppearanceInteractionUserIntent.SetThemeDescriptor(
                                    descriptor.copy(fontFamily = option.fontFamily),
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupSubLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ChoiceChipFlow(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(InkSpacing.X8),
        verticalArrangement = Arrangement.spacedBy(InkSpacing.X4),
    ) {
        content()
    }
}

@Composable
private fun PresetChoiceCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val selectionText =
        stringResource(
            if (selected) R.string.settings_appearance_selected else R.string.settings_appearance_not_selected,
        )
    val semanticsLabel = "$title，$subtitle"
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val scheme = MaterialTheme.colorScheme
    val containerColor =
        if (selected) {
            scheme.primary.copy(alpha = 0.06f)
        } else {
            scheme.surface
        }
    val borderColor =
        when {
            focused && enabled -> scheme.primary
            selected -> scheme.primary.copy(alpha = InkBorder.OutlineSelected)
            else -> scheme.outline.copy(alpha = InkBorder.CardOutlineScroll)
        }

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .heightIn(min = InkSpacing.TouchTargetMin)
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = "$semanticsLabel，$selectionText"
                    this.selected = selected
                    stateDescription = selectionText
                    role = Role.Button
                    if (!enabled) disabled()
                }
                .then(
                    with(PaperInkFocusIndicator) {
                        Modifier.paperInkFocusBorder(focused = focused && enabled, shape = InkShape.Card)
                    },
                )
                .testTag(testTag),
        shape = InkShape.Card,
        color = containerColor,
        border = BorderStroke(InkBorder.Hairline, borderColor),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InkSpacing.CardPaddingH, vertical = InkSpacing.X12),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = appearanceInk(scheme),
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = InkSpacing.X2),
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(InkSpacing.X18),
                )
            }
        }
    }
}

@Composable
private fun ChoicePill(
    title: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val selectionText =
        stringResource(
            if (selected) R.string.settings_appearance_selected else R.string.settings_appearance_not_selected,
        )
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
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
            else -> appearanceInk(scheme)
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
                    contentDescription = "$title，$selectionText"
                    this.selected = selected
                    stateDescription = selectionText
                    role = Role.Button
                    if (!enabled) disabled()
                }
                .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier =
                Modifier.then(
                    with(PaperInkFocusIndicator) {
                        Modifier.paperInkFocusBorder(focused = focused && enabled, shape = InkShape.Chip)
                    },
                ),
            shape = InkShape.Chip,
            color = bgColor,
            contentColor = fgColor,
            border = BorderStroke(InkBorder.Hairline, borderColor),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(horizontal = InkSpacing.ChipPaddingH, vertical = InkSpacing.ChipPaddingV),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun errorText(error: SettingsCapabilityError): String =
    stringResource(
        when (error) {
            SettingsCapabilityError.PermissionDenied -> R.string.settings_appearance_error_permission
            SettingsCapabilityError.PlatformUnavailable -> R.string.settings_appearance_error_platform
            SettingsCapabilityError.InvalidInput -> R.string.settings_appearance_error_invalid
            SettingsCapabilityError.StorageFailure -> R.string.settings_appearance_error_storage
            SettingsCapabilityError.NetworkUnavailable -> R.string.settings_appearance_error_network
            SettingsCapabilityError.AuthenticationExpired -> R.string.settings_appearance_error_auth
            SettingsCapabilityError.AlreadyRunning -> R.string.settings_appearance_error_running
            is SettingsCapabilityError.Unknown -> R.string.settings_appearance_error_unknown
        },
    )

private enum class FactoryPresetOption(
    val descriptor: ThemeDescriptor,
    val titleRes: Int,
    val subtitleRes: Int,
    val testTag: String,
) {
    WENMO_ZHUSHA(
        ThemeDescriptor.WENMO_ZHUSHA,
        R.string.settings_appearance_preset_wenmo_zhusha,
        R.string.settings_appearance_preset_wenmo_zhusha_sub,
        "settings_appearance_preset_wenmo_zhusha",
    ),
    QINGJIAN_YUEBAI(
        ThemeDescriptor.QINGJIAN_YUEBAI,
        R.string.settings_appearance_preset_qingjian_yuebai,
        R.string.settings_appearance_preset_qingjian_yuebai_sub,
        "settings_appearance_preset_qingjian_yuebai",
    ),
    YEHANG_DAILAN(
        ThemeDescriptor.YEHANG_DAILAN,
        R.string.settings_appearance_preset_yehang_dailan,
        R.string.settings_appearance_preset_yehang_dailan_sub,
        "settings_appearance_preset_yehang_dailan",
    ),
    SAIBO_FLUOR(
        ThemeDescriptor.SAIBO_FLUOR,
        R.string.settings_appearance_preset_saibo_fluor,
        R.string.settings_appearance_preset_saibo_fluor_sub,
        "settings_appearance_preset_saibo_fluor",
    ),
}

private enum class ModeOption(val mode: ThemeMode, val labelRes: Int) {
    FOLLOW_SYSTEM(ThemeMode.FOLLOW_SYSTEM, R.string.settings_appearance_mode_follow_system),
    LIGHT(ThemeMode.LIGHT, R.string.settings_appearance_mode_light),
    DARK(ThemeMode.DARK, R.string.settings_appearance_mode_dark),
    ;

    val testTag: String = "settings_appearance_mode_${name.lowercase()}"
}

private enum class AdvancedPaletteOption(val palette: ThemePalette, val labelRes: Int) {
    PAPER_INK(ThemePalette.PAPER_INK, R.string.settings_appearance_palette_paper_ink),
    INDIGO(ThemePalette.INDIGO, R.string.settings_appearance_palette_indigo),
    CYBER(ThemePalette.CYBER, R.string.settings_appearance_palette_cyber),
    MOON_WHITE(ThemePalette.MOON_WHITE, R.string.settings_appearance_palette_moon_white),
    DYNAMIC(ThemePalette.DYNAMIC, R.string.settings_appearance_palette_dynamic),
    ;

    val testTag: String = "settings_appearance_palette_${name.lowercase()}"
}

private enum class TextureOption(val texture: ThemeTexture, val labelRes: Int) {
    SCROLL(ThemeTexture.SCROLL, R.string.settings_appearance_texture_scroll),
    MINIMAL(ThemeTexture.MINIMAL, R.string.settings_appearance_texture_minimal),
    ;

    val testTag: String = "settings_appearance_texture_${name.lowercase()}"
}

private enum class DensityOption(val density: ThemeDensity, val labelRes: Int) {
    STANDARD(ThemeDensity.STANDARD, R.string.settings_appearance_density_standard),
    RELAXED(ThemeDensity.RELAXED, R.string.settings_appearance_density_relaxed),
    COMPACT(ThemeDensity.COMPACT, R.string.settings_appearance_density_compact),
    ;

    val testTag: String = "settings_appearance_density_${name.lowercase()}"
}

private enum class FontOption(val fontFamily: ThemeFontFamily, val labelRes: Int) {
    WENKAI(ThemeFontFamily.WENKAI, R.string.settings_appearance_font_wenkai),
    SYSTEM(ThemeFontFamily.SYSTEM, R.string.settings_appearance_font_system),
    ;

    val testTag: String = "settings_appearance_font_${name.lowercase()}"
}

private enum class ReadingFontOption(val scale: ReadingFontScale, val labelRes: Int) {
    SMALL(ReadingFontScale.SMALL, R.string.settings_appearance_reading_font_small),
    STANDARD(ReadingFontScale.STANDARD, R.string.settings_appearance_reading_font_standard),
    LARGE(ReadingFontScale.LARGE, R.string.settings_appearance_reading_font_large),
    EXTRA_LARGE(ReadingFontScale.EXTRA_LARGE, R.string.settings_appearance_reading_font_extra_large),
    ;

    val testTag: String = "settings_appearance_reading_font_${name.lowercase()}"
}

private enum class ReadingLineOption(val lineHeight: ReadingLineHeight, val labelRes: Int) {
    COMPACT(ReadingLineHeight.COMPACT, R.string.settings_appearance_reading_line_compact),
    STANDARD(ReadingLineHeight.STANDARD, R.string.settings_appearance_reading_line_standard),
    RELAXED(ReadingLineHeight.RELAXED, R.string.settings_appearance_reading_line_relaxed),
    ;

    val testTag: String = "settings_appearance_reading_line_${name.lowercase()}"
}

private const val DURATION_MIN_MS = 200
private const val DURATION_MAX_MS = 2_000
