// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun DictionaryScreen(library: DictationLibrary, tick: () -> Unit, suggestion: String?, consumed: () -> Unit) {
    val rules by library.rules.collectAsState()
    val enabled by library.enabled.collectAsState()
    var editing by remember { mutableStateOf<Replacement?>(null) }
    var adding by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val matches = remember(rules, query) {
        val q = query.trim()
        rules.filter { it.phrase.contains(q, true) || it.replacement.contains(q, true) ||
            it.language?.matches(q) == true }.sortedBy { it.phrase.lowercase() }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item {
            Surface(shape = libraryShape) {
                PreferenceSwitch("Use dictionary", "Replace words and phrases after you finish speaking.", enabled) {
                    tick()
                    library.setDictionaryEnabled(it)
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (rules.isEmpty()) "Replacements" else "Replacements · ${rules.size}",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Button(onClick = { tick(); adding = true }) { Text("+  Add") }
            }
        }
        if (rules.isEmpty()) item {
            Surface(shape = libraryShape) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("tiny flow   →   TinyFlow", style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold)
                    LibraryHint("Add names, shortcuts or words that dictation often gets wrong. Your dictionary stays on this device unless you export it.")
                }
            }
        } else {
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Search words or languages") }, shape = RoundedCornerShape(18.dp),
                    trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("Clear") } })
            }
            if (matches.isEmpty()) item { LibraryHint("No matching entries.") }
            items(matches) { rule ->
                Surface(shape = libraryShape, onClick = { tick(); editing = rule }) {
                    Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(rule.phrase, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("→  ${rule.replacement}", style = MaterialTheme.typography.titleMedium,
                                maxLines = 3, overflow = TextOverflow.Ellipsis)
                            LibraryHint((rule.language?.label ?: "All languages") +
                                if (rule.matchCase) " · Case-sensitive" else "")
                        }
                        Text("Edit", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
    if (adding || editing != null || suggestion != null) {
        ReplacementSheet(library, editing, suggestion, tick) {
            adding = false
            editing = null
            consumed()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReplacementSheet(
    library: DictationLibrary, editing: Replacement?, suggestion: String?, tick: () -> Unit, dismiss: () -> Unit
) {
    val rules by library.rules.collectAsState()
    var phrase by remember { mutableStateOf(editing?.phrase ?: suggestion.orEmpty().replace('\n', ' ').trim()) }
    var output by remember { mutableStateOf(editing?.replacement.orEmpty()) }
    var language by remember { mutableStateOf(editing?.language) }
    var matchCase by remember { mutableStateOf(editing?.matchCase == true) }
    var choosing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val rule = Replacement(phrase.trim(), output.trim(), language, matchCase)
    val error = when {
        editing == null && rules.size >= PersonalDictionary.MAX_RULES -> "Your dictionary is full. Delete an entry to add another."
        phrase.length > Replacement.MAX_PHRASE -> "Shorten the phrase to ${Replacement.MAX_PHRASE} characters."
        output.length > Replacement.MAX_REPLACEMENT -> "Shorten the replacement to ${Replacement.MAX_REPLACEMENT} characters."
        rules.any { it != editing && it.conflicts(rule) } -> "This phrase already has a replacement for this language."
        phrase.isNotBlank() && output.isNotBlank() && !rule.valid() -> "Remove unsupported control characters."
        else -> null
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 560.dp).fillMaxWidth()
            .imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (editing == null) "Add replacement" else "Edit replacement",
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (suggestion != null) LibraryHint("Keep just the word or phrase you want to correct.")
            OutlinedTextField(phrase, { phrase = it }, Modifier.fillMaxWidth(), maxLines = 3,
                label = { Text("When I say") }, placeholder = { Text("tiny flow") }, shape = RoundedCornerShape(18.dp))
            OutlinedTextField(output, { output = it }, Modifier.fillMaxWidth(), maxLines = 4,
                label = { Text("Replace with") }, placeholder = { Text("TinyFlow") }, shape = RoundedCornerShape(18.dp))
            Row(Modifier.fillMaxWidth().clickable { choosing = true }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Language", Modifier.weight(1f))
                Text("${language?.label ?: "All languages"}  ›", style = MaterialTheme.typography.labelLarge)
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().clickable { matchCase = !matchCase },
                verticalAlignment = Alignment.CenterVertically) {
                Text("Match case", Modifier.weight(1f))
                Switch(matchCase, onCheckedChange = { matchCase = it })
            }
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (editing != null) TextButton(onClick = { deleting = true }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = dismiss) { Text("Cancel") }
                Button(enabled = error == null && rule.valid(), onClick = {
                    tick()
                    library.updateRules(if (editing == null) rules + rule else rules.map { if (it == editing) rule else it })
                    dismiss()
                }) { Text("Save") }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (choosing) RuleLanguage({ choosing = false }) { language = it; choosing = false }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete replacement?") },
        text = { Text(editing!!.phrase) },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = { library.updateRules(rules - editing!!); dismiss() }) {
            Text("Delete", color = MaterialTheme.colorScheme.error)
        } })
}

@Composable
private fun RuleLanguage(close: () -> Unit, select: (Language?) -> Unit) {
    var query by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text("Language") }, text = {
        Column {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Search languages") }, shape = RoundedCornerShape(18.dp))
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                if (query.isBlank()) item { TextButton(onClick = { select(null) }) { Text("All languages") } }
                items(Language.entries.filter { it.matches(query) }) { language ->
                    Text(language.label, Modifier.fillMaxWidth().clickable { select(language) }.padding(vertical = 14.dp))
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Cancel") } })
}
