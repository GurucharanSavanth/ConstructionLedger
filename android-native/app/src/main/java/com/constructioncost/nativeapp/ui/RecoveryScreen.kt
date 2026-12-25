package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.constructioncost.nativeapp.data.local.LedgerRecoveryState

@Composable
internal fun StartupScreen(message: String = "Checking local ledger integrity") {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(message, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
internal fun RecoveryScreen(
    state: LedgerRecoveryState,
    detail: String?,
    onRetry: () -> Unit,
    onRestore: (String?) -> Unit,
    onDiagnostic: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().background(WebColors.background).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SetupIcon("shield", size = 54.dp, strokeWidth = 1.7f)
            // The heading has to be true for every state this screen shows, damaged or only interrupted.
            Text(if (state == LedgerRecoveryState.DATABASE_CORRUPTION) "The ledger file looks damaged" else "Your saved data needs attention", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text("Your files are still on this ${deviceWord()}. Do not clear the app\u2019s storage or uninstall it.", color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
            Text(detail?.takeIf { it.isNotBlank() } ?: state.name.replace('_', ' '), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        SetupCard {
            RecoveryStep(1, "Restore your last backup", "Choose the file, then enter its password if it has one.") {
                Button({ onRestore(null) }, Modifier.fillMaxWidth()) { Text("Choose a backup") }
            }
            HorizontalDivider(color = WebColors.line)
            RecoveryStep(2, "No backup? Save a report", "It lists what the app found. It has no amounts in it.") {
                OutlinedButton(onDiagnostic, Modifier.fillMaxWidth()) { Text("Save the report") }
            }
        }
        OutlinedButton(onRetry, Modifier.fillMaxWidth()) { Text("Retry") }
        // When it is this version that cannot open the ledger, no other screen can be reached to get a corrected one.
        SetupCard { AppUpdates(manual = true, share = false) }
        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Recovery instructions", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text("Keep this installation and any external backups. Do not clear app storage or uninstall. Retry after resolving a storage problem, or select a known-good backup. If this began after an update of the app, check for a corrected version. Restoring preserves existing files for another recovery attempt. Recovery is not guaranteed.",
                color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A numbered thing to try. The number is read out with its title. */
@Composable
private fun RecoveryStep(number: Int, title: String, explanation: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.defaultMinSize(36.dp, 36.dp).background(WebColors.ink, CircleShape).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text("$number", color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(explanation, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            action()
        }
    }
}
