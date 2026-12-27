package io.github.artogai.graypipe

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import android.widget.Toast
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import io.github.artogai.graypipe.core.Channel
import io.github.artogai.graypipe.core.Diagnostics
import io.github.artogai.graypipe.youtube.SubscriptionFiles
import kotlinx.coroutines.*

/** Import and export rows of the settings screen. */
@Composable
internal fun SubscriptionTransfer(model: SubscriptionModel) {
    val channels by model.channels.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val message by model.message.collectAsStateWithLifecycle()
    LaunchedEffect(message) {
        message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); model.message.value = null }
    }
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(emptyList<Channel>()) }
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
                val ids = channels.orEmpty().mapTo(mutableSetOf()) { it.id }
                pending = imported.filterNot { it.id in ids }
                if (pending.isEmpty()) model.message.value = R.string.already_imported
            } catch (e: Exception) {
                ensureActive()
                Diagnostics.error("storage", "Import failed: ${e::class.java.simpleName}")
                model.message.value = R.string.import_failed
            }
        }
    }
    val write = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                        it.write(SubscriptionFiles.encode(channels.orEmpty()))
                    }
                }
                model.message.value = R.string.exported
            } catch (e: Exception) {
                ensureActive()
                Diagnostics.error("storage", "Export failed: ${e::class.java.simpleName}")
                model.message.value = R.string.export_failed
            }
        }
    }
    Entry(stringResource(R.string.import_channels), null) { read.launch(arrayOf("*/*")) }
    Entry(stringResource(R.string.export_channels), null, enabled = !channels.isNullOrEmpty()) {
        write.launch("graypipe-subscriptions.json")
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
