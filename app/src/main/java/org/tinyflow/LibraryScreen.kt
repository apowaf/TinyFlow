// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

internal enum class LibrarySection(val title: String) {
    DICTIONARY("Personal dictionary"), HISTORY("Dictation history")
}

internal val libraryShape = RoundedCornerShape(22.dp)

@Composable
internal fun LibraryLinks(library: DictationLibrary, open: (LibrarySection) -> Unit) {
    val rules by library.rules.collectAsState()
    val enabled by library.enabled.collectAsState()
    val history by library.history.collectAsState()
    Surface(shape = libraryShape) {
        Column {
            LibrarySection.entries.forEach { section ->
                val detail = when (section) {
                    LibrarySection.DICTIONARY -> when {
                        !enabled -> "Off"
                        rules.isEmpty() -> "Add words"
                        rules.size == 1 -> "1 entry"
                        else -> "${rules.size} entries"
                    }
                    LibrarySection.HISTORY -> if (history.enabled) "${history.entries.size} of 10" else "Off"
                }
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open(section) }
                    .padding(horizontal = 18.dp, vertical = 17.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(section.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    Text("›", Modifier.padding(start = 12.dp), fontSize = 22.sp)
                }
                if (section == LibrarySection.DICTIONARY)
                    HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = MaterialTheme.colorScheme.background)
            }
        }
    }
}

@Composable
internal fun LibraryScreen(
    section: LibrarySection, library: DictationLibrary, tick: () -> Unit,
    suggestion: String?, consumed: () -> Unit, back: () -> Unit
) {
    BackHandler(onBack = back)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { tick(); back() }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text("‹  Main", fontSize = 16.sp)
        }
        Spacer(Modifier.weight(1f))
        if (section == LibrarySection.DICTIONARY) DictionaryFiles(library)
    }
    Text(section.title, style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
    when (section) {
        LibrarySection.DICTIONARY -> DictionaryScreen(library, tick, suggestion, consumed)
        LibrarySection.HISTORY -> HistoryScreen(library, tick)
    }
}

@Composable
internal fun LibraryHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun HistoryScreen(library: DictationLibrary, tick: () -> Unit) {
    val history by library.history.collectAsState()
    val context = LocalContext.current
    var retentionMenu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var disable by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var suggestion by remember { mutableStateOf<String?>(null) }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    fun delete(item: HistoryEntry) {
        val current = library.history.value
        library.updateHistory(current.copy(entries = current.entries - item))
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item {
            Surface(shape = libraryShape) {
                Column {
                    PreferenceSwitch("Save dictations", "Keep the last 10 confirmed texts on this device.", history.enabled) { on ->
                        tick()
                        if (!on && history.entries.isNotEmpty()) disable = true
                        else library.updateHistory(history.copy(enabled = on))
                    }
                    if (history.enabled) {
                        HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = MaterialTheme.colorScheme.background)
                        Row(Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("Auto-delete after", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Box {
                                TextButton(onClick = { tick(); retentionMenu = true }) { Text("${history.retention.label} ▾") }
                                DropdownMenu(retentionMenu, { retentionMenu = false }) {
                                    Retention.entries.forEach { option ->
                                        DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                            tick()
                                            retentionMenu = false
                                            library.updateHistory(history.copy(retention = option))
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (!history.enabled) item {
            LibraryHint("History is off. Last dictation stays in memory for up to two minutes so you can recover text or add a word. Audio is never saved.")
        } else if (history.entries.isEmpty()) item {
            LibraryHint("Your next confirmed dictation will appear here. Only text is saved, never audio.")
        } else {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tap to copy · Swipe to delete", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { confirmClear = true }) { Text("Clear all") }
                }
            }
            items(history.entries, key = { it.id }) { item ->
                val state = rememberSwipeToDismissBoxState()
                var menu by remember { mutableStateOf(false) }
                SwipeToDismissBox(state, modifier = Modifier.clip(libraryShape),
                    onDismiss = { delete(item) },
                    backgroundContent = {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(20.dp),
                            contentAlignment = if (state.dismissDirection == SwipeToDismissBoxValue.StartToEnd)
                                Alignment.CenterStart else Alignment.CenterEnd) {
                            Text("Delete", color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }) {
                    Surface(shape = libraryShape, modifier = Modifier.fillMaxWidth(), onClick = {
                        tick()
                        if (!context.copySensitiveText(item.text))
                            Toast.makeText(context, "Could not copy text.", Toast.LENGTH_SHORT).show()
                    }) {
                        Column(Modifier.padding(start = 18.dp, end = 12.dp, bottom = 16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(format.format(Date(item.time)), Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Box {
                                    TextButton(onClick = { menu = true }) { Text("More") }
                                    DropdownMenu(menu, { menu = false }) {
                                        DropdownMenuItem(text = { Text(if (expanded == item.id) "Collapse" else "Show full text") },
                                            onClick = { expanded = if (expanded == item.id) null else item.id; menu = false })
                                        DropdownMenuItem(text = { Text("Add to dictionary") },
                                            onClick = { suggestion = item.text; menu = false })
                                        DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; delete(item) })
                                    }
                                }
                            }
                            Text(item.text, maxLines = if (expanded == item.id) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
    if (confirmClear || disable) AlertDialog(onDismissRequest = { confirmClear = false; disable = false },
        title = { Text(if (disable) "Turn off history?" else "Clear history?") },
        text = { Text("All saved dictations will be deleted from this device.") },
        dismissButton = { TextButton(onClick = { confirmClear = false; disable = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = {
                library.updateHistory(history.copy(enabled = !disable, entries = emptyList()))
                confirmClear = false
                disable = false
            }) { Text(if (disable) "Turn off and delete" else "Delete all", color = MaterialTheme.colorScheme.error) }
        })
    suggestion?.let { text ->
        ReplacementSheet(library, null, text, tick) { suggestion = null }
    }
}
