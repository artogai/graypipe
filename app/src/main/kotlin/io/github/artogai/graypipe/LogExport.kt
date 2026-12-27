package io.github.artogai.graypipe

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.artogai.graypipe.core.Diagnostics
import java.time.LocalDate
import kotlinx.coroutines.*

/** The settings row that saves the logs. The viewer picks the place, so nothing is shared on its own. */
@Composable
internal fun LogExport() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val write = rememberLauncherForActivityResult(CreateDocument("text/plain")) { uri: Uri? ->
        if (uri != null) scope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use(AppDiagnostics::export)
                }
                R.string.logs_exported
            } catch (e: Exception) {
                ensureActive()
                Diagnostics.error("storage", "Log export failed: ${e::class.java.simpleName}")
                R.string.log_export_failed
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    Entry(stringResource(R.string.export_logs), stringResource(R.string.export_logs_detail)) {
        write.launch("graypipe-logs-${LocalDate.now()}.txt")
    }
}
