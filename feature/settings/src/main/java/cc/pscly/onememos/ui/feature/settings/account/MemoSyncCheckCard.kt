package cc.pscly.onememos.ui.feature.settings.account

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cc.pscly.onememos.domain.settings.MemoCheckResult
import cc.pscly.onememos.domain.settings.MemoCheckStatus
import cc.pscly.onememos.domain.settings.MemoSyncCheck
import cc.pscly.onememos.feature.settings.R
import cc.pscly.onememos.ui.component.InkCard
import cc.pscly.onememos.ui.theme.InkSpacing
import cc.pscly.onememos.ui.theme.PaperInkAlertDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MemoCheckUiState(val running: Boolean = false, val result: MemoCheckResult? = null)

@HiltViewModel
class MemoSyncCheckViewModel @Inject constructor(private val check: MemoSyncCheck) : ViewModel() {
    private val mutable = MutableStateFlow(MemoCheckUiState())
    val state = mutable.asStateFlow()

    fun start() {
        if (mutable.value.running) return
        mutable.value = MemoCheckUiState(running = true)
        viewModelScope.launch {
            val result = try {
                check.run()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                MemoCheckResult(MemoCheckStatus.UNEXPECTED_RESPONSE)
            }
            mutable.value = MemoCheckUiState(result = result)
        }
    }
}

@Composable
internal fun MemoSyncCheckCard(
    running: Boolean,
    enabled: Boolean,
    result: MemoCheckResult?,
    onRun: () -> Unit,
) {
    var confirm by remember(enabled, running) { mutableStateOf(false) }
    InkCard {
        Text(
            text = stringResource(R.string.memo_check_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = if (result == null) stringResource(R.string.memo_check_explanation) else checkMessage(result),
            style = MaterialTheme.typography.bodyLarge,
            color = if (result != null && result.status != MemoCheckStatus.SUCCESS) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(top = InkSpacing.X8),
        )
        OutlinedButton(
            onClick = { confirm = true },
            enabled = enabled && !running,
            modifier = Modifier.padding(top = InkSpacing.X10)
                .fillMaxWidth().heightIn(min = InkSpacing.TouchTargetMin)
                .testTag("settings_memo_check"),
        ) {
            Text(stringResource(if (running) R.string.memo_check_running else R.string.memo_check_action))
        }
    }
    if (confirm) {
        PaperInkAlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.memo_check_title)) },
            text = { Text(stringResource(R.string.memo_check_warning)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    onRun()
                }) { Text(stringResource(R.string.memo_check_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.settings_account_cancel)) }
            },
        )
    }
}

@Composable
private fun checkMessage(result: MemoCheckResult): String =
    when (result.status) {
        MemoCheckStatus.SUCCESS -> stringResource(R.string.memo_check_ok, result.elapsedMs)
        MemoCheckStatus.BUSY -> stringResource(R.string.memo_check_busy)
        MemoCheckStatus.UNAVAILABLE -> stringResource(R.string.memo_check_unavailable)
        MemoCheckStatus.TIMEOUT -> stringResource(R.string.memo_check_timeout)
        MemoCheckStatus.NETWORK -> stringResource(R.string.memo_check_network)
        MemoCheckStatus.UNEXPECTED_RESPONSE -> stringResource(R.string.memo_check_unexpected)
        MemoCheckStatus.CLEANUP_UNCONFIRMED -> stringResource(R.string.memo_check_cleanup, result.reference.orEmpty())
    }
