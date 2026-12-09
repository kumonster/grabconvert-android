@file:OptIn(ExperimentalLayoutApi::class)

package com.grabconvert.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch

object Nav { var tab by mutableIntStateOf(0) }

private val ACCENTS: Map<String, Pair<Long, Long>> = linkedMapOf(
    "green" to (0xFF1FD37A to 0xFF000000), "blue" to (0xFF4D8DFF to 0xFFFFFFFF), "violet" to (0xFF9B7CFF to 0xFFFFFFFF),
    "orange" to (0xFFFF8A3D to 0xFF000000), "pink" to (0xFFFF5D97 to 0xFF000000), "red" to (0xFFE8483F to 0xFFFFFFFF),
    "white" to (0xFFE6E6E6 to 0xFF000000),
)

@Composable
fun GrabTheme(content: @Composable () -> Unit) {
    val p = Engine.prefs
    val dark = when (p.s("theme", "dark")) { "light" -> false; "system" -> isSystemInDarkTheme(); else -> true }
    val key = p.s("accent", "green")
    var (ac, on) = ACCENTS[key] ?: ACCENTS.getValue("green")
    if (key == "white" && !dark) { ac = 0xFF222222; on = 0xFFFFFFFF }
    val acc = Color(ac); val onAcc = Color(on)
    val cs = if (dark) darkColorScheme(
        primary = acc, onPrimary = onAcc, background = Color(0xFF000000), onBackground = Color.White,
        surface = Color(0xFF121212), onSurface = Color.White, surfaceVariant = Color(0xFF262626),
        onSurfaceVariant = Color(0xFFA3A3A3), outline = Color(0xFF3A3A3A), secondaryContainer = Color(0xFF262626),
        onSecondaryContainer = Color.White,
    ) else lightColorScheme(
        primary = acc, onPrimary = onAcc, background = Color(0xFFE4E4DF), onBackground = Color(0xFF151515),
        surface = Color.White, onSurface = Color(0xFF151515), surfaceVariant = Color(0xFFE8E8E3),
        onSurfaceVariant = Color(0xFF666666), outline = Color(0xFFC8C8C0), secondaryContainer = Color(0xFFE8E8E3),
        onSecondaryContainer = Color(0xFF151515),
    )
    val scale = when (p.s("size", "m")) { "s" -> 0.9f; "l" -> 1.15f; else -> 1f }
    val d = LocalDensity.current
    val view = LocalView.current
    SideEffect {
        (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view).isAppearanceLightStatusBars = !dark }
    }
    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * scale)) {
        MaterialTheme(colorScheme = cs, content = content)
    }
}

private val NAV: List<Pair<String, ImageVector>> = listOf(
    "Convert" to Icons.Default.Refresh, "Download" to Icons.Default.KeyboardArrowDown, "Tools" to Icons.Default.Build,
    "Library" to Icons.Default.Menu, "Settings" to Icons.Default.Settings,
)

@Composable
fun GrabApp() {
    val shared by Engine.sharedUrl.collectAsState()
    LaunchedEffect(shared) { if (shared != null) Nav.tab = 1 }
    GrabTheme {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NAV.forEachIndexed { i, (label, icon) ->
                        NavigationBarItem(selected = Nav.tab == i, onClick = { Nav.tab = i },
                            icon = { Icon(icon, contentDescription = label) }, label = { Text(label, maxLines = 1) })
                    }
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad).statusBarsPadding()) {
                when (Nav.tab) {
                    0 -> ConvertScreen(); 1 -> DownloadScreen(); 2 -> ToolsScreen(); 3 -> LibraryScreen(); else -> SettingsScreen()
                }
            }
        }
    }
}

// ---------- shared pieces ----------
@Composable
private fun Page(title: String, sub: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(18.dp))
        content()
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Hint(t: String) = Text(t, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Heading(t: String) = Text(t, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) = FilterChip(
    selected = selected, onClick = onClick, label = { Text(label) },
    colors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.colorScheme.onSurface, selectedLabelColor = MaterialTheme.colorScheme.surface),
)

@Composable
private fun Select(label: String, value: String, options: List<Pair<String, String>>, hint: String? = null,
                   enabled: Boolean = true, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(label, fontWeight = FontWeight.SemiBold)
        Box {
            OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text(options.firstOrNull { it.first == value }?.second ?: value, Modifier.weight(1f))
                Text("▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (k, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { open = false; onPick(k) }) }
            }
        }
        if (hint != null) Hint(hint)
    }
}

@Composable
private fun ToggleRow(label: String, desc: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(label, fontWeight = FontWeight.SemiBold); if (desc != null) Hint(desc) }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun picked(ctx: Context, uri: Uri): Picked {
    var name = "file"; var size = 0L
    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); val s = c.getColumnIndex(OpenableColumns.SIZE)
            if (n >= 0) name = c.getString(n) ?: name
            if (s >= 0) size = c.getLong(s)
        }
    }
    return Picked(uri, name, size)
}

private fun sizeText(b: Long) = if (b > 1_000_000) "%.1f MB".format(b / 1e6) else "${maxOf(1, b / 1000)} KB"
private val QS = listOf("best", "2160", "1440", "1080", "720", "480")
private fun qLab(x: String) = if (x == "best") "Best available" else "${x}p"
private val ABR = listOf("320", "256", "192", "128", "96")
private fun aLab(x: String) = if (x == "320") "Best (320 kbps)" else "$x kbps"
private val VQ = listOf("high" to "High (large file)", "bal" to "Balanced", "small" to "Small file")
private val VH = listOf("0" to "Keep original size", "1080" to "1080p", "720" to "720p", "480" to "480p")
private const val ABR_HINT = "kbps is how much data each second of sound uses. Higher sounds better but makes a bigger file. " +
    "It can't go above the quality of the original. FLAC and WAV are lossless, so this doesn't apply to them."
private const val VH_HINT = "The number is the picture height in pixels. 1080p is Full HD, 720p is HD."

// ---------- Convert ----------
@Composable
fun ConvertScreen() {
    val ctx = LocalContext.current
    var files by remember { mutableStateOf(listOf<Picked>()) }
    var target by remember { mutableStateOf<String?>(null) }
    var iq by remember { mutableStateOf("90") }; var iw by remember { mutableStateOf("0") }; var iwc by remember { mutableStateOf("") }
    var abr by remember { mutableStateOf("320") }; var vq by remember { mutableStateOf("bal") }; var vh by remember { mutableStateOf("0") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        files = files + uris.map { picked(ctx, it) }; target = null
    }
    val kinds = files.map { kindOf(it.name) }.toSet()
    val targets = if (kinds.isEmpty()) emptyList() else kinds.map { Engine.targetsFor(it).toSet() }.reduce { a, b -> a intersect b }.toList()

    Page("Convert files", "Change a file into a different format. Your original file is never changed.") {
        Text("1  Choose your files", fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text("Choose files") }
        files.forEachIndexed { i, f ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${f.name}  ·  ${sizeText(f.size)}", Modifier.weight(1f), maxLines = 1)
                TextButton(onClick = { files = files.filterIndexed { j, _ -> j != i }; target = null }) { Text("Remove") }
            }
        }
        if (files.isNotEmpty()) {
            Heading("2  Convert to")
            if (targets.isEmpty()) Hint(if ("doc" in kinds) "Word and Office documents can't be converted on mobile yet. Text, Markdown, images, audio and video can."
                else "These files have no format in common. Choose one type of file at a time.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                targets.forEach { t -> Chip(t.uppercase(), target == t) { target = t } }
            }
        }
        val t = target
        if (t != null) {
            Heading("3  Options")
            val imgOut = "image" in kinds && t in listOf("png", "jpg", "webp", "pdf")
            if (imgOut) {
                Select("Image quality", iq, listOf("100" to "Maximum", "90" to "High", "75" to "Medium", "55" to "Small file"),
                    "Lower quality makes the file smaller but loses some detail. High is right for most photos.") { iq = it }
                Select("Image size", iw, listOf("0" to "Keep original size", "1920" to "1920 px wide", "1280" to "1280 px wide", "800" to "800 px wide", "c" to "Custom width"),
                    "Width is how many pixels across the picture is. The height adjusts to match, so the picture is never stretched.") { iw = it }
                if (iw == "c") OutlinedTextField(iwc, { iwc = it.filter(Char::isDigit) }, label = { Text("Width in pixels, e.g. 1000") }, singleLine = true)
            }
            if (t in listOf("mp3", "m4a", "ogg", "opus"))
                Select("Audio quality", abr, ABR.map { it to aLab(it) }, ABR_HINT) { abr = it }
            if (t in listOf("mp4", "mkv", "webm") && "video" in kinds) {
                Select("Video quality", vq, VQ, "Higher quality keeps more detail and makes a bigger file.") { vq = it }
                Select("Video size", vh, VH, VH_HINT) { vh = it }
            }
            Spacer(Modifier.height(12.dp))
            Button(onClick = {
                val o = ConvOpts(iq.toInt(), if (iw == "c") iwc.toIntOrNull() ?: 0 else iw.toInt(), abr.toInt(), vq, vh.toInt())
                files.forEach { Engine.convert(it, t, o) }
                files = emptyList(); target = null; Nav.tab = 3
            }) { Text("Convert to ${t.uppercase()}" + if (files.size > 1) " (${files.size})" else "") }
        }
    }
}

// ---------- Download ----------
@Composable
fun DownloadScreen() {
    val p = Engine.prefs
    val clip = LocalClipboardManager.current
    val shared by Engine.sharedUrl.collectAsState()
    var url by remember { mutableStateOf("") }
    var audio by remember { mutableStateOf(false) }
    var quality by remember { mutableStateOf(p.s("quality", "best")) }
    var vfmt by remember { mutableStateOf(p.s("vfmt", "mp4")) }
    var afmt by remember { mutableStateOf(p.s("afmt", "mp3")) }
    var abr by remember { mutableStateOf(p.s("abr", "320")) }
    var playlist by remember { mutableStateOf(false) }
    var subs by remember { mutableStateOf(p.b("subs", false)) }
    LaunchedEffect(shared) { shared?.let { url = it; Engine.sharedUrl.value = null } }

    Page("Download from a link", "Paste a link from almost any site, or share one to GrabConvert from another app. Best quality is the default.") {
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Paste a link here") }, singleLine = true,
            trailingIcon = { TextButton(onClick = { clip.getText()?.text?.let { url = it.trim() } }) { Text("Paste") } })
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Video", !audio) { audio = false }; Chip("Audio only", audio) { audio = true }
        }
        if (!audio) {
            Select("Video quality", quality, QS.map { it to qLab(it) }) { quality = it }
            Select("Format", vfmt, listOf("mp4", "mkv", "webm").map { it to it }) { vfmt = it }
        } else {
            Select("Audio quality", abr, ABR.map { it to aLab(it) }, ABR_HINT) { abr = it }
            Select("Format", afmt, listOf("mp3", "m4a", "flac", "opus", "wav").map { it to it }) { afmt = it }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Whole playlist", playlist) { playlist = !playlist }
            if (!audio) Chip("Subtitles", subs) { subs = !subs }
        }
        Spacer(Modifier.height(16.dp))
        Button(enabled = url.isNotBlank(), onClick = {
            Engine.download(DlReq(url.trim(), audio, quality, if (audio) afmt else vfmt, abr, playlist, subs && !audio))
            url = ""; Nav.tab = 3
        }) { Text("Download") }
        Spacer(Modifier.height(14.dp))
        Hint("Only download what you have the right to save. Site terms and copyright still apply.")
    }
}

// ---------- Tools ----------
private fun parseMs(s: String): Long? {
    if (s.isBlank()) return null
    val parts = s.trim().split(":").map { it.toDoubleOrNull() ?: return null }
    var t = 0.0
    parts.forEach { t = t * 60 + it }
    return (t * 1000).toLong()
}

@Composable
fun ToolsScreen() {
    val ctx = LocalContext.current
    var tool by remember { mutableStateOf("trim") }
    var file by remember { mutableStateOf<Picked?>(null) }
    var start by remember { mutableStateOf("0:00") }; var end by remember { mutableStateOf("") }
    var vq by remember { mutableStateOf("bal") }; var vh by remember { mutableStateOf("720") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) file = picked(ctx, u) }
    Page("Tools", "Quick fixes for files you already have.") {
        Select("Tool", tool, listOf("trim" to "Trim video or audio", "shrink" to "Shrink video size"),
            if (tool == "trim") "Cut out a section of a video or audio file. Times look like 1:30." else "Re-encodes the video so the file takes less space.") { tool = it }
        OutlinedButton(onClick = { pick.launch(arrayOf("video/*", "audio/*")) }) { Text(file?.name ?: "Choose a file") }
        Spacer(Modifier.height(8.dp))
        if (tool == "trim") {
            OutlinedTextField(start, { start = it }, Modifier.fillMaxWidth(), label = { Text("Start (e.g. 0:30)") }, singleLine = true)
            OutlinedTextField(end, { end = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("End (empty = until the end)") }, singleLine = true)
        } else {
            Select("Video quality", vq, VQ) { vq = it }
            Select("Video size", vh, VH.drop(1), VH_HINT) { vh = it }
        }
        Spacer(Modifier.height(16.dp))
        Button(enabled = file != null, onClick = {
            val f = file ?: return@Button
            if (tool == "trim") Engine.trim(f, parseMs(start) ?: 0L, parseMs(end)) else Engine.shrink(f, vh.toInt(), vq)
            file = null; Nav.tab = 3
        }) { Text("Run") }
    }
}

// ---------- Library ----------
@Composable
fun LibraryScreen() {
    val ctx = LocalContext.current
    val list by Engine.items.collectAsState()
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
        Text("Library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Everything you've converted or downloaded. Files are saved in Downloads/${Engine.prefs.s("folder", "GrabConvert")}.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        if (list.isEmpty()) Text("Nothing yet. Convert or download something.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn {
            items(list, key = { it.id }) { w ->
                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(w.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1)
                        val (label, col) = when (w.st) {
                            St.QUEUED -> "Waiting" to MaterialTheme.colorScheme.onSurfaceVariant
                            St.RUNNING -> "Working" to MaterialTheme.colorScheme.primary
                            St.DONE -> "Done" to Color(0xFF4CD98C)
                            St.ERROR -> "Failed" to Color(0xFFFF6B6B)
                        }
                        Text(label, color = col, style = MaterialTheme.typography.labelMedium)
                    }
                    if (w.st == St.RUNNING || w.st == St.QUEUED) {
                        Spacer(Modifier.height(6.dp))
                        if (w.progress > 0f) LinearProgressIndicator(progress = { w.progress }, Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (w.info.isNotEmpty()) Hint(w.info)
                    }
                    if (w.error != null) Text(w.error, color = Color(0xFFFF6B6B), style = MaterialTheme.typography.bodySmall)
                    Row {
                        if (w.st == St.DONE && w.uri != null) {
                            TextButton(onClick = {
                                try { ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(w.uri, w.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                                catch (e: Exception) { Toast.makeText(ctx, "No app can open this file.", Toast.LENGTH_SHORT).show() }
                            }) { Text("Open") }
                            TextButton(onClick = {
                                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(w.mime)
                                    .putExtra(Intent.EXTRA_STREAM, w.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                            }) { Text("Share") }
                        }
                        if (w.st == St.RUNNING || w.st == St.QUEUED) TextButton(onClick = { Engine.cancel(w.id) }) { Text("Cancel") }
                        else TextButton(onClick = { Engine.remove(w.id) }) { Text("Remove") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                }
            }
        }
    }
}

// ---------- Settings ----------
@Composable
fun SettingsScreen() {
    val p = Engine.prefs
    val scope = rememberCoroutineScope()
    var upd by remember { mutableStateOf("") }
    Page("Settings", "Change how GrabConvert looks and works.") {
        Heading("Appearance")
        Text("Theme", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("dark" to "Dark", "light" to "Light", "system" to "Match system").forEach { (k, l) -> Chip(l, p.s("theme", "dark") == k) { p.put("theme", k) } }
        }
        Spacer(Modifier.height(12.dp))
        Text("Accent color", fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ACCENTS.forEach { (k, v) ->
                Box(Modifier.size(30.dp).clip(CircleShape).background(Color(v.first))
                    .border(if (p.s("accent", "green") == k) 2.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                    .clickable { p.put("accent", k) })
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Text size", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("s" to "Small", "m" to "Medium", "l" to "Large").forEach { (k, l) -> Chip(l, p.s("size", "m") == k) { p.put("size", k) } }
        }

        Heading("Saving files")
        OutlinedTextField(p.s("folder", "GrabConvert"), { p.put("folder", it) }, Modifier.fillMaxWidth(),
            label = { Text("Folder name") }, supportingText = { Text("Files are saved in Downloads/${p.s("folder", "GrabConvert")}") }, singleLine = true)
        ToggleRow("Notifications", "Tell me when a job finishes.", p.b("notify", true)) { p.put("notify", it) }

        Heading("Download defaults")
        Select("Video quality", p.s("quality", "best"), QS.map { it to qLab(it) }) { p.put("quality", it) }
        Select("Video format", p.s("vfmt", "mp4"), listOf("mp4", "mkv", "webm").map { it to it }) { p.put("vfmt", it) }
        Select("Audio format", p.s("afmt", "mp3"), listOf("mp3", "m4a", "flac", "opus", "wav").map { it to it }) { p.put("afmt", it) }
        Select("Audio quality", p.s("abr", "320"), ABR.map { it to aLab(it) }) { p.put("abr", it) }
        ToggleRow("Add subtitles", "Include subtitles in video downloads when available.", p.b("subs", false)) { p.put("subs", it) }
        Hint("These are the starting choices on the Download page. Restart the app to apply changes there.")

        Heading("Maintenance")
        Text("Update download engine", fontWeight = FontWeight.SemiBold)
        Hint("Fixes downloads when a site changes.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { upd = "Updating…"; scope.launch { upd = Engine.updateEngine() } }) { Text("Update") }
            Spacer(Modifier.width(12.dp)); Hint(upd)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { Engine.clearFinished() }) { Text("Clear history") }
            OutlinedButton(onClick = { p.reset("theme", "accent", "size") }) { Text("Reset appearance") }
        }
        Spacer(Modifier.height(16.dp))
        Hint(if (Engine.ffmpegPath != null) "Extra formats (MP3, FLAC, WAV, OGG, Opus, MKV, WebM, GIF): available."
             else "Extra formats (MP3, FLAC, WAV, OGG, Opus, MKV, WebM, GIF) for converting local files: not available in this build. Downloads still support them.")
        Engine.initError?.let { Hint("Download engine error: $it") }
        Hint("GrabConvert 1.0")
    }
}
