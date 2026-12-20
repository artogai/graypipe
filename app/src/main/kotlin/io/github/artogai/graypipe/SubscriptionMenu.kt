package io.github.artogai.graypipe

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import io.github.artogai.graypipe.core.Channel
import io.github.artogai.graypipe.core.Diagnostics
import io.github.artogai.graypipe.youtube.SubscriptionFiles
import kotlinx.coroutines.*

@Composable
internal fun SubscriptionMenu(channels: List<Channel>, model: SubscriptionModel) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(emptyList<Channel>()) }
    var menu by remember { mutableStateOf(false) }
    val read = rememberLauncherForActivityResult(OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    val bytes = checkNotNull(resolver.openInputStream(uri)).use { input ->
                        val buffer = ByteArray(4_000_001)
                        var count = 0
                        while (count < buffer.size) {
                            val n = input.read(buffer, count, buffer.size - count)
                            if (n <= 0) break
                            count += n
                        }
                        require(count < buffer.size)
                        buffer.decodeToString(0, count)
                    }
                    SubscriptionFiles.decode(bytes)
                }
                val ids = channels.mapTo(mutableSetOf()) { it.id }
                pending = imported.filterNot { it.id in ids }
                if (pending.isEmpty()) model.message.value = R.string.already_imported
            } catch (e: Exception) {
                ensureActive()
                Diagnostics.warn("storage", "Import failed: ${e::class.java.simpleName}")
                model.message.value = R.string.import_failed
            }
        }
    }
    val write = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                        it.write(SubscriptionFiles.encode(channels))
                    }
                }
                model.message.value = R.string.exported
            } catch (e: Exception) {
                ensureActive()
                Diagnostics.warn("storage", "Export failed: ${e::class.java.simpleName}")
                model.message.value = R.string.export_failed
            }
        }
    }
    val diagnostics = rememberLauncherForActivityResult(CreateDocument("text/plain")) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(AppDiagnostics.read()) }
                }
                model.message.value = R.string.diagnostics_exported
            } catch (e: Exception) {
                ensureActive()
                model.message.value = R.string.export_failed_generic
            }
        }
    }
    Box {
        Action(R.drawable.ic_more, R.string.manage_channels) { menu = true }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.import_channels)) },
                onClick = { menu = false; read.launch(arrayOf("*/*")) })
            DropdownMenuItem(text = { Text(stringResource(R.string.export_channels)) }, enabled = channels.isNotEmpty(),
                onClick = { menu = false; write.launch("graypipe-subscriptions.json") })
            // Logs hold no video or channel identities and no signed links.
            DropdownMenuItem(text = { Text(stringResource(R.string.export_diagnostics)) },
                onClick = { menu = false; diagnostics.launch("graypipe-diagnostics.txt") })
        }
    }
    if (pending.isNotEmpty()) AlertDialog(
        onDismissRequest = { pending = emptyList() },
        text = { Text(pluralStringResource(R.plurals.import_prompt, pending.size, pending.size)) },
        confirmButton = { TextButton(onClick = { model.follow(pending); pending = emptyList() }) {
            Text(stringResource(R.string.import_channels))
        } },
        dismissButton = { TextButton(onClick = { pending = emptyList() }) { Text(stringResource(android.R.string.cancel)) } },
    )
}
