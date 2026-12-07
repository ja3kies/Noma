package dev.juuri.noma.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.juuri.noma.BuildConfig
import dev.juuri.noma.R
import dev.juuri.noma.updates.GithubPreviewFeed
import dev.juuri.noma.updates.PreviewRelease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data object Empty : UpdateState
    data object Error : UpdateState
    data class Available(val release: PreviewRelease, val noBrowser: Boolean = false) : UpdateState
}

@Composable
internal fun PreviewUpdatesDialog(onClose: () -> Unit) {
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val current = state
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.preview_updates_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(stringResource(R.string.preview_updates_installed, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
                Text(
                    when (current) {
                        UpdateState.Idle -> stringResource(R.string.preview_updates_intro)
                        UpdateState.Checking -> stringResource(R.string.preview_updates_checking)
                        UpdateState.Current -> stringResource(R.string.preview_updates_current)
                        UpdateState.Empty -> stringResource(R.string.preview_updates_empty)
                        UpdateState.Error -> stringResource(R.string.preview_updates_error)
                        is UpdateState.Available -> stringResource(
                            R.string.preview_updates_available, current.release.code
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                if (current is UpdateState.Available) {
                    Text(stringResource(
                        if (current.noBrowser) R.string.preview_updates_no_browser
                        else R.string.preview_updates_install
                    ))
                }
            }
        },
        confirmButton = {
            Button(
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                enabled = current != UpdateState.Checking,
                onClick = {
                    if (current is UpdateState.Available) {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(current.release.pageUrl)))
                        } catch (_: ActivityNotFoundException) {
                            state = current.copy(noBrowser = true)
                        }
                    } else {
                        state = UpdateState.Checking
                        scope.launch {
                            state = try {
                                val release = withContext(Dispatchers.IO) { GithubPreviewFeed.get() }
                                when {
                                    release == null -> UpdateState.Empty
                                    release.code <= BuildConfig.VERSION_CODE -> UpdateState.Current
                                    else -> UpdateState.Available(release)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                UpdateState.Error
                            }
                        }
                    }
                }
            ) {
                Text(stringResource(
                    if (current is UpdateState.Available) R.string.preview_updates_open
                    else R.string.preview_updates_check
                ))
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } }
    )
}
