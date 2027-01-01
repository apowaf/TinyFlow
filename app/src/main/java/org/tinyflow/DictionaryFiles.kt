// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Only dictionary entries cross the document picker boundary. */
@Composable
internal fun DictionaryFiles(library: DictationLibrary) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rules by library.rules.collectAsState()
    var additions by remember { mutableStateOf<List<Replacement>?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun message(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val snapshot = rules
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                        it.write(PersonalDictionary.encode(snapshot))
                    }
                }.isSuccess
            }
            busy = false
            message(if (saved) "Dictionary exported." else "Could not write the file. Try another location.")
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val snapshot = rules
            val incoming = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = ByteArrayOutputStream()
                    checkNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            require(bytes.size() + n <= PersonalDictionary.MAX_FILE_BYTES)
                            bytes.write(buffer, 0, n)
                        }
                    }
                    val decoded = PersonalDictionary.decode(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
                    PersonalDictionary.merge(snapshot, decoded).drop(snapshot.size)
                }.getOrNull()
            }
            busy = false
            when {
                incoming == null -> message("Choose a TinyFlow dictionary JSON file. The limit is 500 entries.")
                incoming.isEmpty() -> message("No new entries found.")
                else -> additions = incoming
            }
        }
    }
    TextButton(enabled = !busy, onClick = { import.launch(arrayOf("application/json", "text/plain")) }) { Text("Import") }
    TextButton(enabled = !busy && rules.isNotEmpty(), onClick = { export.launch("TinyFlow-dictionary.json") }) { Text("Export") }
    additions?.let { entries ->
        AlertDialog(onDismissRequest = { additions = null }, title = { Text("Import dictionary?") },
            text = { Text("Add ${entries.size} new replacements? Your existing entries will stay unchanged.") },
            dismissButton = { TextButton(onClick = { additions = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    val merged = runCatching { PersonalDictionary.merge(rules, entries) }.getOrNull()
                    if (merged == null) message("The limit is 500 entries.") else library.updateRules(merged)
                    additions = null
                }) { Text("Import") }
            })
    }
}
