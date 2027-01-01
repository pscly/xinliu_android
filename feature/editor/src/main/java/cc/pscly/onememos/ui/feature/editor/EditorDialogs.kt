package cc.pscly.onememos.ui.feature.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import cc.pscly.onememos.domain.model.MemoLocalVersion
import cc.pscly.onememos.ui.theme.InkSpacing
import cc.pscly.onememos.ui.theme.PaperInkAlertDialog
import cc.pscly.onememos.ui.util.DateTimeFormatter

@Composable
internal fun UnsavedEditorDialog(
    canSave: Boolean,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
) {
    PaperInkAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("保存这次修改？") },
        text = { Text(if (canSave) "返回后，未保存的修改会丢失。" else "内容已清空。放弃修改会保留原记录。") },
        confirmButton = {
            if (canSave) TextButton(onClick = onSave) { Text("保存并返回") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDiscard) { Text("放弃修改", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("继续写") }
            }
        },
    )
}

@Composable
internal fun LocalVersionsDialog(
    current: String,
    versions: List<MemoLocalVersion>,
    canRestore: Boolean,
    onRestore: (MemoLocalVersion) -> Unit,
    onDismiss: () -> Unit,
) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    val version = versions.getOrNull(index) ?: return
    PaperInkAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (versions.size == 1) "本地版本" else "本地版本  ${index + 1} / ${versions.size}") },
        text = {
            key(index) {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(InkSpacing.X10),
                ) {
                    if (versions.size > 1) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { index-- }, enabled = index > 0) { Text("较新一版") }
                            TextButton(onClick = { index++ }, enabled = index < versions.lastIndex) { Text("较早一版") }
                        }
                    }
                    val label = if (version.similar) "相近正文" else "同步前的记录"
                    Text(
                        text = "$label · ${DateTimeFormatter.formatYmdHm(version.editedAt)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    SelectionContainer { Text(version.content.ifBlank { "无正文" }) }
                    if (version.attachments.isNotEmpty()) {
                        Text("可补回 ${version.attachments.size} 个本地附件", style = MaterialTheme.typography.bodySmall)
                    }
                    Text("当前正文", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    SelectionContainer { Text(current.ifBlank { "无正文" }) }
                    Text(
                        if (canRestore) "载入后可以继续修改，点击保存才会更新原记录。" else "请先保存当前修改或等待同步完成。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onRestore(version) }, enabled = canRestore) { Text("载入编辑器") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}
