// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlin.math.*

private val Ink = Color(0xff1a1b19)
private val Lime = Color(0xffdafa87)
private val Paper = Color(0xfff6f6f1)

class MainActivity : ComponentActivity() {
    private val permission = Manifest.permission.RECORD_AUDIO
    private var mic by mutableStateOf(false)
    private var voiceIme by mutableStateOf(false)
    private val requestMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        mic = it
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onResume() {
        super.onResume()
        DictationLibrary.get(this).refresh()
        mic = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        voiceIme = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .enabledInputMethodList.any {
                it.component == ComponentName(this, VoiceInputMethodService::class.java)
            }
    }

    private fun allowMic() {
        val prefs = getPreferences(MODE_PRIVATE)
        if (prefs.getBoolean("asked", false) && !shouldShowRequestPermissionRationale(permission)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        } else {
            prefs.edit { putBoolean("asked", true) }
            requestMic.launch(permission)
        }
    }

    private fun toggle(on: Boolean) {
        if (BuildConfig.LITE_BUILD) return
        val service = Intent(this, MicService::class.java)
        if (!on) stopService(service)
        else try {
            startForegroundService(service)
            val prefs = getPreferences(MODE_PRIVATE)
            if (!prefs.getBoolean("offeredNotifications", false)) {
                prefs.edit { putBoolean("offeredNotifications", true) }
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } catch (_: RuntimeException) {
            Toast.makeText(this, "Could not start. Check microphone access and try again.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = if (dark) darkColorScheme(
                primary = Lime, onPrimary = Ink, background = Color(0xff101110), surface = Color(0xff242522),
                onSurface = Paper, onSurfaceVariant = Color(0xffbcbeb6)
            ) else lightColorScheme(
                primary = Ink, onPrimary = Color.White, background = Paper, surface = Color.White,
                onSurface = Ink, onSurfaceVariant = Color(0xff61635b)
            )
            MaterialTheme(colorScheme = colors) {
                val connected by BubbleService.connected.collectAsState()
                val service by MicService.running.collectAsState()
                Home(mic, connected, service != null, voiceIme, ::allowMic, ::toggle,
                    openAccessibility = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    openKeyboardSettings = { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                    copy = { text -> copySensitiveText(text) })
            }
        }
    }
}

@Composable
private fun Home(
    mic: Boolean, connected: Boolean, enabled: Boolean, voiceIme: Boolean,
    allowMic: () -> Unit, toggle: (Boolean) -> Unit, openAccessibility: () -> Unit,
    openKeyboardSettings: () -> Unit, copy: (String) -> Unit
) {
    var consent by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val context = LocalContext.current
    val placement = remember(context) { FloatingBubble.preferences(context) }
    var snap by remember { mutableStateOf(placement.getBoolean(FloatingBubble.SNAP, true)) }
    var captions by remember { mutableStateOf(placement.getBoolean(FloatingBubble.CAPTIONS, false)) }
    var live by remember { mutableStateOf(placement.getBoolean(LIVE_TYPING, true)) }
    var clean by remember { mutableStateOf(placement.getBoolean(CLEAN_SPEECH, true)) }
    val installingDetector by Models.detecting.collectAsState()
    val detectorError by Models.detectorError.collectAsState()
    var auto by remember(installingDetector, detectorError) {
        mutableStateOf(!detectorError && placement.getBoolean(AUTO_LANGUAGE, false))
    }
    val feedback = remember(context) { InteractionSounds.preferences(context) }
    var sounds by remember { mutableStateOf(feedback.getBoolean(InteractionSounds.KEY, true)) }
    val recordingPrefs = remember(context) { RecordingLimit.preferences(context) }
    var recordingLimit by remember { mutableStateOf(RecordingLimit.read(recordingPrefs)) }
    var limitPicker by remember { mutableStateOf(false) }
    val view = LocalView.current
    val tick = { BubbleStyle.tick(view, placement) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var haptics by remember { mutableStateOf(placement.getBoolean(BubbleStyle.HAPTICS, true)) }
    val selected by Models.current.collectAsState()
    val language = selected ?: Models.selected(context)
    val pack = Models.pack(context, language)
    val download by Models.download.collectAsState()
    val modelRevision by Models.invalidation.collectAsState()
    val library = remember(context) { DictationLibrary.get(context) }
    val recent by library.recent.collectAsState()
    var section by rememberSaveable { mutableStateOf<LibrarySection?>(null) }
    var suggestion by remember { mutableStateOf<String?>(null) }
    val until by BubbleService.snoozeUntil.collectAsState()
    val snoozed = enabled && until != 0L
    var minutes by remember(until) { mutableIntStateOf(10) }
    LaunchedEffect(until) {
        while (until > 0) {
            val remaining = until - android.os.SystemClock.elapsedRealtime()
            if (remaining <= 0) break
            minutes = ((remaining + 59999) / 60000).toInt()
            kotlinx.coroutines.delay((remaining - (minutes - 1) * 60000L).coerceAtLeast(1))
        }
    }
    val downloading = download?.let { it.error == null } == true
    val installed = remember(pack, modelRevision, download) { pack.ready }
    val ready = mic && connected && installed
    val keyboardReady = mic && voiceIme && installed
    var picker by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = colors.onSurface) {
        Column(
            Modifier.safeDrawingPadding().imePadding().wrapContentWidth().widthIn(max = 560.dp)
                .fillMaxWidth().padding(horizontal = 18.dp)
        ) {
            val scroll = rememberScrollState()
            Spacer(Modifier.height(18.dp))
            section?.let { current ->
                LibraryScreen(current, library, tick, suggestion, { suggestion = null },
                    back = { section = null; suggestion = null })
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_wave), null, Modifier.size(30.dp))
                Spacer(Modifier.width(9.dp))
                Text(stringResource(R.string.app_name), fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
                Spacer(Modifier.weight(1f))
                Text(if (downloading) "Downloading" else if (installed) "Offline" else "Setup", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
                    modifier = Modifier.border(1.dp, colors.onSurfaceVariant.copy(alpha = .25f), CircleShape)
                        .padding(horizontal = 13.dp, vertical = 6.dp))
            }
            Spacer(Modifier.height(16.dp))
            Segment(listOf("Main", "Appearance", "Guide"), page) { page = it; tick() }
            Spacer(Modifier.height(12.dp))
            if (page == 2) {
                Guide(placement, tick)
                return@Column
            }
            if (page == 1) {
                Appearance(placement, tick) {
                    Surface(shape = RoundedCornerShape(20.dp)) {
                        Column {
                            if (!BuildConfig.LITE_BUILD) {
                                PreferenceSwitch("Snap to side", "Slide to the nearest edge after dragging", snap) {
                                    tick()
                                    snap = it
                                    placement.edit { putBoolean(FloatingBubble.SNAP, snap) }
                                }
                                HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.background)
                            }
                            PreferenceSwitch("Live typing", "Show drafts in compatible editors. Finish to keep them.", live) {
                                tick()
                                live = it
                                placement.edit { putBoolean(LIVE_TYPING, it) }
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.background)
                            PreferenceSwitch("Clean up speech", "Remove fillers and accidental repeats in supported languages", clean) {
                                tick()
                                clean = it
                                placement.edit { putBoolean(CLEAN_SPEECH, it) }
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.background)
                            PreferenceSwitch("Detect language", when {
                                installingDetector -> "Downloading offline detector…"
                                detectorError -> "Detector unavailable. Tap to try again."
                                auto -> "Uses your chosen languages. Manual switches take priority."
                                else -> "Download 3.7 MiB to detect among chosen languages. Adds up to 2 seconds."
                            }, auto || installingDetector) {
                                if (!installingDetector) {
                                    tick()
                                    if (it) Models.enableDetection(context) else {
                                        auto = false
                                        placement.edit { putBoolean(AUTO_LANGUAGE, false) }
                                    }
                                }
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.background)
                            PreferenceSwitch("Live captions", "Show words on screen while you speak", captions) {
                                tick()
                                captions = it
                                placement.edit { putBoolean(FloatingBubble.CAPTIONS, captions) }
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.background)
                            PreferenceSwitch("Dictation sounds", "Start, cancel and finish", sounds) {
                                tick()
                                sounds = it
                                feedback.edit { putBoolean(InteractionSounds.KEY, sounds) }
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.background)
                            PreferenceSwitch("Haptics", "Light taps for gestures and settings", haptics) {
                                if (!it) tick()
                                haptics = it
                                placement.edit { putBoolean(BubbleStyle.HAPTICS, it) }
                                if (it) tick()
                            }
                        }
                    }
                }
                return@Column
            }
            Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                Spacer(Modifier.height(6.dp))
                if (!BuildConfig.LITE_BUILD) {
                    Surface(shape = RoundedCornerShape(28.dp), color = Ink, contentColor = Paper) {
                        Column(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(start = 22.dp, top = 16.dp, end = 18.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Floating bubble", style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.SemiBold)
                                    Text(when {
                                        snoozed -> "Snoozed · $minutes min left"
                                        enabled -> "On · ${language.label}"
                                        ready -> "Off · Ready to turn on"
                                        else -> "Off · Finish setup below"
                                    }, color = Color(0xffc8cac0), style = MaterialTheme.typography.bodyMedium)
                                }
                                Switch(enabled, onCheckedChange = { tick(); toggle(it) }, enabled = ready || enabled,
                                    colors = SwitchDefaults.colors(checkedTrackColor = Lime, checkedThumbColor = Ink,
                                        uncheckedTrackColor = Color(0xff42443e), uncheckedThumbColor = Paper,
                                        disabledUncheckedTrackColor = Color(0xff333530),
                                        disabledUncheckedThumbColor = Color(0xff999b92)))
                            }
                            WaveArt(enabled && !snoozed)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                if (keyboardReady) {
                    Text("Try dictation", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("Tap the field, then use your keyboard's mic to speak.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(18.dp))
                    DictationField(draft, { draft = it }, tick)
                    Spacer(Modifier.height(12.dp))
                }
                Surface(shape = RoundedCornerShape(22.dp)) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Dictation language", style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant)
                                Text(language.label, style = MaterialTheme.typography.titleLarge)
                            }
                            OutlinedButton(onClick = { tick(); picker = true }, enabled = !downloading) { Text("Change") }
                        }
                        val task = download
                        if (task != null && task.error == null) {
                            LinearProgressIndicator(progress = { task.percent / 100f },
                                modifier = Modifier.padding(vertical = 12.dp).fillMaxWidth())
                            Text("Installing ${task.language.label} · ${task.percent}%", style = MaterialTheme.typography.bodySmall)
                        } else if (!installed || task?.error != null) {
                            val requested = task?.language ?: language
                            Text(task?.error ?: "Download once from Hugging Face for offline use.",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (task?.error != null) colors.error else colors.onSurfaceVariant)
                            OutlinedButton(onClick = {
                                tick()
                                Models.download(context, Models.pack(context, requested), task?.repairLegacy == true)
                            },
                                modifier = Modifier.padding(top = 10.dp).fillMaxWidth()) {
                                Text(if (task == null) "Download ${requested.label}" else "Retry ${requested.label}")
                            }
                        } else if (pack.needsRepairOption) {
                            TextButton(onClick = { tick(); Models.download(context, pack, repairLegacy = true) }) {
                                Text("Repair older language files")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Surface(shape = RoundedCornerShape(22.dp)) {
                    Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Recording limit", style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant)
                            Text(recordingLimit.label, style = MaterialTheme.typography.titleLarge)
                            Text("Maximum recording duration for keyboard mic and Quick Settings.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant)
                        }
                        OutlinedButton(onClick = { tick(); limitPicker = true }) { Text("Change") }
                    }
                }
                Spacer(Modifier.height(12.dp))
                LibraryLinks(library) { tick(); section = it }
                recent?.let { item ->
                    Spacer(Modifier.height(12.dp))
                    Surface(shape = RoundedCornerShape(22.dp)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Last dictation", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                TextButton(onClick = { tick(); copy(item.text) }) { Text("Copy") }
                                TextButton(onClick = { tick(); library.clearRecent() }) { Text("Dismiss") }
                            }
                            Text("Available for two minutes.", color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = {
                                tick()
                                suggestion = item.text
                                section = LibrarySection.DICTIONARY
                            }) { Text("Add to dictionary") }
                        }
                    }
                }
                Spacer(Modifier.height(22.dp))
                if (BuildConfig.LITE_BUILD) {
                    if (!keyboardReady) {
                        Text("Set up ${stringResource(R.string.app_name)}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Text("Download a language and allow microphone access. Enable TinyFlow Lite Voice Input to use a compatible keyboard's mic, or add TinyFlow Lite to Quick Settings.",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(18.dp))
                        Surface(shape = RoundedCornerShape(22.dp)) {
                            Column {
                                PermissionRow(1, "Microphone", "Needed to record your voice", mic, "Allow") { tick(); allowMic() }
                                HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.background, thickness = 2.dp)
                                PermissionRow(2, "Input Method", "Enable TinyFlow Lite as an input method", voiceIme, "Set up") {
                                    tick(); openKeyboardSettings()
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    Text("Quick Settings", style = MaterialTheme.typography.titleMedium)
                    Text("Open Quick Settings, edit your tiles, and add TinyFlow Lite. Tap the tile to dictate, then paste your copied words.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    Text("Keyboard mic and Quick Settings do not need accessibility access.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(when {
                        snoozed -> "Bubble paused"
                        enabled && keyboardReady -> "Using the bubble"
                        enabled -> "Try dictation"
                        ready -> "Ready to dictate"
                        else -> "Set up TinyFlow"
                    }, style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text(when {
                        snoozed -> "The bubble will return automatically. Shake your phone to wake it on supported devices."
                        enabled -> "Hold to talk. Release to insert or drag down to × to cancel. For hands-free recording, tap once or slide inward during a hold until you feel a tick, then release."
                        ready -> "Use your usual keyboard. Hold the bubble to talk or tap once for hands-free dictation."
                        else -> "Choose a language and allow access to dictate in your apps."
                    },
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(18.dp))
                    if (snoozed) {
                        Button(onClick = { tick(); BubbleService.resumeBubble() }, Modifier.fillMaxWidth()) { Text("Resume now") }
                    } else if (!enabled) {
                        Surface(shape = RoundedCornerShape(22.dp)) {
                            Column {
                                PermissionRow(1, "Microphone", "Audio starts on touch. Drags discard it.", mic, "Allow") { tick(); allowMic() }
                                HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.background, thickness = 2.dp)
                                PermissionRow(2, "Accessibility", "Only needed for the persistent bubble; not keyboard mic or Quick Settings", connected, "Set up") {
                                    tick()
                                    consent = true
                                }
                                HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.background, thickness = 2.dp)
                                PermissionRow(3, "Input Method", "Enable TinyFlow as an input method", voiceIme, "Set up") {
                                    tick()
                                    openKeyboardSettings()
                                }
                            }
                        }
                        if (ready) {
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = { tick(); toggle(true) }, Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                                Text("Turn on bubble", fontSize = 16.sp)
                            }
                            Text("Optional notifications let you turn it off from the notification shade.",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 8.dp))
                        }
                    } else {
                        if (!keyboardReady) DictationField(draft, { draft = it }, tick)
                        Text("Drag right away to move the bubble. Drop it on the sleep icon to snooze for 10 minutes.",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (enabled && !voiceIme) {
                        Spacer(Modifier.height(16.dp))
                        Surface(shape = RoundedCornerShape(22.dp)) {
                            PermissionRow(3, "Input Method", "Enable TinyFlow as an input method", false, "Set up") {
                                tick(); openKeyboardSettings()
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
                HorizontalDivider(color = colors.onSurfaceVariant.copy(alpha = .16f))
                Spacer(Modifier.height(16.dp))
                Text("TinyFlow is open source · GPL-3.0-or-later\nTinyASR processes speech on this device. No recordings are saved or uploaded.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(32.dp))
            }
        }
    }
    if (picker) LanguagePicker(language, { picker = false }) { choice ->
        tick()
        val option = Models.pack(context, choice)
        if (option.ready) Models.select(context, choice) else Models.download(context, option)
        picker = false
    }
    if (limitPicker) AlertDialog(
        onDismissRequest = { limitPicker = false },
        title = { Text("Recording limit") },
        text = {
            Column {
                Text("Maximum recording duration for keyboard mic and Quick Settings.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp))
                RecordingLimit.entries.forEach { option ->
                    val selectedOption = option == recordingLimit
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable {
                                tick()
                                recordingLimit = option
                                RecordingLimit.select(context, option)
                                limitPicker = false
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selectedOption, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(option.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { limitPicker = false }) { Text("Cancel") } }
    )
    if (consent) AlertDialog(
        onDismissRequest = { consent = false },
        title = { Text("Allow accessibility access?") },
        text = { Text("Accessibility is only needed for the persistent bubble, not the keyboard mic or Quick Settings. Android gives accessibility services broad access to screen content. TinyFlow checks the focused app, input type and keyboard visibility and cursor positions to show the bubble and revise your dictated text while you speak. It skips password fields and does not read surrounding text.\n\nIn Accessibility settings, select TinyFlow and turn on the service. If Android says “Not working”, switch the service off and back on. Return here to enable the bubble.") },
        confirmButton = { TextButton(onClick = { consent = false; openAccessibility() }) { Text("Agree and continue") } },
        dismissButton = { TextButton(onClick = { consent = false }) { Text("Cancel") } }
    )
}

@Composable
private fun DictationField(draft: String, onDraftChange: (String) -> Unit, tick: () -> Unit) {
    OutlinedTextField(value = draft, onValueChange = onDraftChange, minLines = 3,
        placeholder = { Text("Tap to open your keyboard") }, modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { tick(); onDraftChange("") }, enabled = draft.isNotEmpty()) { Text("Clear") }
    }
}

@Composable
internal fun PreferenceSwitch(title: String, detail: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = value, onCheckedChange = null)
    }
}

@Composable
private fun PermissionRow(number: Int, name: String, detail: String, granted: Boolean, action: String, onTap: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).background(if (granted) Lime else colors.background, CircleShape),
            contentAlignment = Alignment.Center) {
            Text(if (granted) "✓" else number.toString(), fontWeight = FontWeight.SemiBold,
                color = if (granted) Ink else colors.onSurface)
        }
        Column(Modifier.padding(horizontal = 12.dp).weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (!granted) OutlinedButton(onClick = onTap, contentPadding = PaddingValues(horizontal = 14.dp)) {
            Text(action)
        }
    }
}

@Composable
private fun WaveArt(on: Boolean) {
    Canvas(Modifier.fillMaxWidth().height(78.dp).padding(top = 12.dp, bottom = 14.dp)) {
        val count = (size.width / 6.dp.toPx()).toInt().coerceAtLeast(1)
        for (i in 0..count) {
            val t = i.toFloat() / count
            val shape = exp(-((t - .33f) * 8).pow(2)) + .7f * exp(-((t - .68f) * 10).pow(2))
            val height = size.height * (.035f + shape * (.22f + .20f * abs(sin(i * .92f))))
            val x = size.width * t
            drawLine(Lime.copy(alpha = if (on) 1f else .72f), Offset(x, center.y - height),
                Offset(x, center.y + height), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}
