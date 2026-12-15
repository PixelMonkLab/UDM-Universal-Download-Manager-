package com.pixelmonklab.udm

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var bubbleOn by mutableStateOf(false)
    private var firefoxOn by mutableStateOf(false)
    private var wantBubble = false
    private var update by mutableStateOf<Release?>(null)
    private var showUpdate by mutableStateOf(false)
    private var updateProgress by mutableStateOf(-1f)
    private var updateError by mutableStateOf<String?>(null)
    private var whatsNew by mutableStateOf<Pair<String, String>?>(null)
    private var showAbout by mutableStateOf(false)
    private var engineMsg by mutableStateOf<String?>(null)

    private val askNotes = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        bubbleOn = Prefs.bubble(this) && BubbleService.canDraw(this)
        firefoxOn = Prefs.firefox(this)
        BubbleService.refresh(this)
        // Downloads that were running when the app was closed continue now.
        if (Jobs.all.value.any { it.status == Status.QUEUED }) DownloadService.send(this, DownloadService.ACTION_KICK)
        if (Build.VERSION.SDK_INT >= 33 && !Prefs.askedNotifications(this) &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            Prefs.setAskedNotifications(this)
            askNotes.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        debugHooks(intent)
        termsOk = Prefs.termsAccepted(this) || (BuildConfig.DEBUG && intent.getBooleanExtra("udm_test", false))
        if (BuildConfig.DEBUG && intent.getBooleanExtra("udm_test", false)) Prefs.acceptTerms(this)
        whatsNew = Updater.takeWhatsNew(this)
        autoChecks()
        setContent { UdmTheme { Home(); Dialogs() } }
    }

    /** Once every 6 hours: is there a newer UDM? Once a week: refresh the video engine (yt-dlp) so sites keep working. */
    private fun autoChecks() {
        val p = getSharedPreferences("udm", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("update_checked", 0) > 6 * 3600_000L) lifecycleScope.launch {
            runCatching { Updater.check() }.getOrNull()?.let { r ->
                p.edit().putLong("update_checked", now).apply()
                if (Updater.isNewer(r.version, BuildConfig.VERSION_NAME)) update = r
            }
        }
        // Safe while downloading: the update waits until no download is using the engine.
        if (now - p.getLong("engine_updated", 0) > 7 * 24 * 3600_000L) lifecycleScope.launch {
            runCatching { Engine.updateEngine(this@MainActivity) }.onSuccess {
                p.edit().putLong("engine_updated", now).apply()
            }
        }
    }

    private fun checkNow() = lifecycleScope.launch {
        Toast.makeText(this@MainActivity, "Checking for updates…", Toast.LENGTH_SHORT).show()
        val r = runCatching { Updater.check() }
        val rel = r.getOrNull()
        when {
            r.isFailure -> Toast.makeText(this@MainActivity, "Couldn't reach GitHub. Check your internet.", Toast.LENGTH_LONG).show()
            rel != null && Updater.isNewer(rel.version, BuildConfig.VERSION_NAME) -> { update = rel; showUpdate = true }
            else -> Toast.makeText(this@MainActivity, "UDM ${BuildConfig.VERSION_NAME} is the newest version.", Toast.LENGTH_LONG).show()
        }
    }

    private fun installUpdate(r: Release) {
        if (!Updater.canInstall(this)) {
            Toast.makeText(this, "Allow UDM to install updates, then tap Update again", Toast.LENGTH_LONG).show()
            Updater.askInstallPermission(this); return
        }
        updateError = null
        updateProgress = 0f
        lifecycleScope.launch {
            runCatching { Updater.downloadAndInstall(this@MainActivity, r) { updateProgress = it } }
                .onFailure { updateError = it.message ?: "Update failed"; updateProgress = -1f }
                .onSuccess { updateProgress = 1f }
        }
    }

    private fun updateEngine() = lifecycleScope.launch {
        engineMsg = "Updating the video engine…"
        engineMsg = runCatching { Engine.updateEngine(this@MainActivity) }.fold(
            { if (it.contains("ALREADY", true)) "The video engine is already up to date (${Engine.engineVersion(this@MainActivity)})."
              else "Video engine updated to ${Engine.engineVersion(this@MainActivity)}." },
            { "Couldn't update the video engine: ${it.message?.take(120)}" })
        getSharedPreferences("udm", MODE_PRIVATE).edit().putLong("engine_updated", System.currentTimeMillis()).apply()
    }

    private var termsOk by mutableStateOf(true)

    @Composable
    private fun Dialogs() {
        if (!termsOk) AlertDialog(
            onDismissRequest = {},
            title = { Text("Before you start") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { TermsText() } },
            confirmButton = { Button(onClick = { Prefs.acceptTerms(this); termsOk = true }, modifier = Modifier.testTag("agree")) { Text("I agree") } },
            dismissButton = { TextButton(onClick = { finishAffinity() }) { Text("Quit") } },
        )
        whatsNew?.let { (v, notes) ->
            AlertDialog(onDismissRequest = { whatsNew = null },
                title = { Text("What's new in UDM $v") },
                text = { Text(notes.ifBlank { "UDM was updated." }.take(3000), Modifier.verticalScroll(rememberScrollState())) },
                confirmButton = { TextButton(onClick = { whatsNew = null }) { Text("OK") } })
        }
        update?.takeIf { showUpdate }?.let { r ->
            AlertDialog(onDismissRequest = { if (updateProgress < 0f) showUpdate = false },
                title = { Text("UDM ${r.version} is available") },
                text = {
                    Column {
                        Text("You have ${BuildConfig.VERSION_NAME}.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text(r.notes.take(1500), Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                            style = MaterialTheme.typography.bodySmall)
                        if (updateProgress >= 0f) {
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(progress = { updateProgress }, Modifier.fillMaxWidth())
                            Text(if (updateProgress >= 1f) "Installing…" else "Downloading update… ${(updateProgress * 100).toInt()}%",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        updateError?.let { Text(it, color = UdmRed, style = MaterialTheme.typography.bodySmall) }
                    }
                },
                confirmButton = { Button(onClick = { installUpdate(r) }, enabled = updateProgress < 0f) { Text("Update") } },
                dismissButton = { TextButton(onClick = { showUpdate = false; updateProgress = -1f }) { Text("Later") } })
        }
        engineMsg?.let { m ->
            AlertDialog(onDismissRequest = { engineMsg = null }, title = { Text("Video engine") }, text = { Text(m) },
                confirmButton = { TextButton(onClick = { engineMsg = null }) { Text("OK") } })
        }
        if (showAbout) AlertDialog(onDismissRequest = { showAbout = false },
            title = { Text("UDM ${BuildConfig.VERSION_NAME}") },
            text = { Column {
                Text("Universal Download Manager for Android.\nVideo engine: yt-dlp ${Engine.engineVersion(this@MainActivity)} with FFmpeg.\n\nDownloads stay on your phone. Nothing is sent anywhere else. Free and open source (GPL-3.0), with absolutely no warranty.")
                Spacer(Modifier.height(10.dp))
                TermsText()
            } },
            confirmButton = { TextButton(onClick = { showAbout = false }) { Text("OK") } })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        debugHooks(intent)
    }

    /** Test-only switches used by the automatic emulator test (debug builds only). */
    private fun debugHooks(i: Intent) {
        if (!BuildConfig.DEBUG) return
        if (i.getBooleanExtra("udm_bubble", false)) setBubble(true)
        if (i.getBooleanExtra("udm_firefox", false)) setFirefox(true)
        if (i.getBooleanExtra("udm_record", false)) Recording.start(this)
        i.getStringExtra("udm_browser")?.let { BrowserActivity.open(this, it) }
        i.getStringExtra("udm_file")?.let { u ->
            DownloadService.enqueue(this, Job(url = u, title = u.substringAfterLast('/'), choiceLabel = "File",
                format = "", kind = "file", fileName = u.substringAfterLast('/').substringBefore('?')))
        }
        if (i.getBooleanExtra("udm_pause_all", false)) DownloadService.send(this, DownloadService.ACTION_PAUSE_ALL)
        if (i.getBooleanExtra("udm_resume_all", false))
            Jobs.all.value.filter { it.status == Status.PAUSED }.forEach { DownloadService.send(this, DownloadService.ACTION_RESUME, it.id) }
    }

    override fun onResume() {
        super.onResume()
        if (wantBubble && BubbleService.canDraw(this)) { wantBubble = false; setBubble(true) }
        bubbleOn = Prefs.bubble(this) && BubbleService.canDraw(this)
    }

    private fun setBubble(on: Boolean) {
        if (on && !BubbleService.canDraw(this)) {
            wantBubble = true
            Toast.makeText(this, "Allow UDM to “Display over other apps”, then come back", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        Prefs.setBubble(this, on)
        bubbleOn = on
        BubbleService.refresh(this)
    }

    private fun setFirefox(on: Boolean) {
        Prefs.setFirefox(this, on)
        firefoxOn = on
        BubbleService.refresh(this)
        if (on) Toast.makeText(this, "Now install the UDM add-on in Firefox (button below)", Toast.LENGTH_LONG).show()
    }

    private fun open(job: Job) {
        val i = Notify.openFile(this, job) ?: return
        try { startActivity(i) } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No app can open this file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(job: Job) {
        val uri = job.contentUri ?: return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(job.mime ?: "*/*")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Home() {
        val jobs by Jobs.all.collectAsState()
        var filter by remember { mutableStateOf(0) }
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp))
                                .background(Brush.linearGradient(listOf(UdmBlue, UdmViolet))), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Download, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("UDM", fontWeight = FontWeight.Bold)
                                Text("Universal Download Manager", style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    },
                    actions = {
                        var menu by remember { mutableStateOf(false) }
                        if (update != null) IconButton(onClick = { showUpdate = true }) {
                            Icon(Icons.Filled.SystemUpdate, "Update available", tint = UdmGreen)
                        }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Menu") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Browser") }, onClick = { menu = false; BrowserActivity.open(this@MainActivity) })
                            DropdownMenuItem(text = { Text("Record screen (video without a link)") }, onClick = { menu = false; Recording.start(this@MainActivity) })
                            if (jobs.any { it.status == Status.DONE })
                                DropdownMenuItem(text = { Text("Clear finished") }, onClick = { menu = false; Jobs.clearFinished() })
                            DropdownMenuItem(text = { Text("Check for updates") }, onClick = { menu = false; checkNow() })
                            DropdownMenuItem(text = { Text("Update video engine") }, onClick = { menu = false; updateEngine() })
                            DropdownMenuItem(text = { Text("About UDM") }, onClick = { menu = false; showAbout = true })
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            },
        ) { pad ->
            val shown = when (filter) {
                1 -> jobs.filter { it.status != Status.DONE }
                2 -> jobs.filter { it.status == Status.DONE }
                else -> jobs
            }
            LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                update?.let { r ->
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = UdmGreen.copy(alpha = .15f)),
                            modifier = Modifier.clickable { showUpdate = true }) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.SystemUpdate, null, tint = UdmGreen)
                                Spacer(Modifier.width(10.dp))
                                Text("UDM ${r.version} is available", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                TextButton(onClick = { showUpdate = true }) { Text("Update") }
                            }
                        }
                    }
                }
                item { LinkCard() }
                item { BubbleCard() }
                item { FirefoxCard() }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState())) {
                        listOf("All", "Active", "Finished").forEachIndexed { i, t ->
                            val n = when (i) { 1 -> jobs.count { it.status != Status.DONE }; 2 -> jobs.count { it.status == Status.DONE }; else -> jobs.size }
                            FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text("$t ($n)") })
                        }
                    }
                }
                if (shown.isEmpty()) item {
                    Text(
                        if (jobs.isEmpty()) "No downloads yet.\n\nIn any app: Share → UDM, or copy a link and tap the bubble."
                        else "Nothing here.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 28.dp).fillMaxWidth(),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                items(shown, key = { it.id }) { JobCard(it) }
            }
        }
    }

    @Composable
    private fun LinkCard() {
        var text by remember { mutableStateOf("") }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp)) {
                Text("Download a video or file", fontWeight = FontWeight.SemiBold)
                Text("Paste a link, or browse: every download in UDM's browser comes here.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    placeholder = { Text("Paste a link…") }, modifier = Modifier.fillMaxWidth().testTag("home_link"),
                    trailingIcon = {
                        IconButton(onClick = {
                            val clip = getSystemService(ClipboardManager::class.java).primaryClip
                            if (clip != null && clip.itemCount > 0) text = clip.getItemAt(0).coerceToText(this@MainActivity).toString()
                        }) { Icon(Icons.Filled.ContentPaste, "Paste") }
                    },
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { BrowserActivity.open(this@MainActivity) }, modifier = Modifier.weight(1f).testTag("open_browser")) {
                        Icon(Icons.Filled.Language, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Browser")
                    }
                    Button(
                        onClick = {
                            val u = findUrl(text)
                            if (u != null) { startActivity(PanelActivity.forUrl(this@MainActivity, u)); text = "" }
                            else if (text.isNotBlank()) { BrowserActivity.open(this@MainActivity, "https://www.google.com/search?q=" + Uri.encode(text)); text = "" }
                        },
                        enabled = text.isNotBlank(), modifier = Modifier.weight(1f),
                    ) { Text(if (findUrl(text) != null || text.isBlank()) "Find video" else "Search") }
                }
            }
        }
    }

    @Composable
    private fun BubbleCard() {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Row(Modifier.clickable { setBubble(!bubbleOn) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Floating bubble", fontWeight = FontWeight.SemiBold)
                    Text("Stays over every app. Copy a video link anywhere, tap the bubble, pick a quality.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(10.dp))
                Switch(checked = bubbleOn, onCheckedChange = { setBubble(it) }, modifier = Modifier.testTag("bubble_switch"))
            }
        }
    }

    @Composable
    private fun FirefoxCard() {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp)) {
                Row(Modifier.clickable { setFirefox(!firefoxOn) }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Catch Firefox downloads", fontWeight = FontWeight.SemiBold)
                        Text("With the UDM add-on in Firefox for Android, its downloads and videos go to UDM, like on a computer.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(10.dp))
                    Switch(checked = firefoxOn, onCheckedChange = { setFirefox(it) }, modifier = Modifier.testTag("firefox_switch"))
                }
                if (firefoxOn) TextButton(onClick = {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://addons.mozilla.org/android/addon/udm-download-manager/"))
                        .setPackage("org.mozilla.firefox")
                    try { startActivity(i) } catch (_: ActivityNotFoundException) {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=org.mozilla.firefox")))
                    }
                }) { Text("Get the add-on in Firefox") }
            }
        }
    }

    @Composable
    private fun JobCard(j: Job) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.clickable(enabled = j.status == Status.DONE) { open(j) }) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = 76.dp, height = 48.dp).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                    if (j.thumbnail != null) AsyncImage(j.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Icon(if (j.audio != null) Icons.Filled.MusicNote else if (j.kind == "recording") Icons.Filled.Videocam else Icons.Filled.Download, null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(j.fileName ?: j.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(4.dp))
                    val (label, color) = when (j.status) {
                        Status.QUEUED -> "Waiting" to MaterialTheme.colorScheme.onSurfaceVariant
                        Status.RUNNING -> listOfNotNull("${(j.progress * 100).toInt()}%",
                            if (j.kind == "file" && j.sizeBytes > 0) "${bytes(j.doneBytes).ifEmpty { "0 B" }} of ${bytes(j.sizeBytes)}" else null,
                            j.speed.ifEmpty { null }).joinToString(" · ") to UdmBlue
                        Status.PAUSED -> (if (j.kind == "file" && j.sizeBytes > 0) "Paused · ${bytes(j.doneBytes).ifEmpty { "0 B" }} of ${bytes(j.sizeBytes)}"
                            else "Paused · ${(j.progress * 100).toInt()}%") to UdmAmber
                        Status.DONE -> listOf(j.choiceLabel, bytes(j.sizeBytes)).filter { it.isNotEmpty() }.joinToString(" · ") to UdmGreen
                        Status.ERROR -> (j.error ?: "Failed") to UdmRed
                    }
                    Text(label, color = color, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (j.status == Status.RUNNING || j.status == Status.PAUSED || j.status == Status.QUEUED) {
                        Spacer(Modifier.height(6.dp))
                        if (j.status == Status.RUNNING && j.progress <= 0f) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { j.progress }, modifier = Modifier.fillMaxWidth(),
                            color = if (j.status == Status.PAUSED) UdmAmber else UdmBlue)
                    }
                }
                Spacer(Modifier.width(4.dp))
                when (j.status) {
                    Status.RUNNING, Status.QUEUED -> {
                        IconButton(onClick = { DownloadService.send(this@MainActivity, DownloadService.ACTION_PAUSE, j.id) }) { Icon(Icons.Filled.Pause, "Pause") }
                        IconButton(onClick = { DownloadService.send(this@MainActivity, DownloadService.ACTION_CANCEL, j.id) }) { Icon(Icons.Filled.Close, "Cancel") }
                    }
                    Status.PAUSED -> {
                        IconButton(onClick = { DownloadService.send(this@MainActivity, DownloadService.ACTION_RESUME, j.id) }) { Icon(Icons.Filled.PlayArrow, "Resume") }
                        IconButton(onClick = { DownloadService.send(this@MainActivity, DownloadService.ACTION_CANCEL, j.id) }) { Icon(Icons.Filled.Close, "Cancel") }
                    }
                    Status.ERROR -> {
                        IconButton(onClick = { DownloadService.send(this@MainActivity, DownloadService.ACTION_RESUME, j.id) }) { Icon(Icons.Filled.Refresh, "Retry") }
                        IconButton(onClick = { DownloadService.send(this@MainActivity, DownloadService.ACTION_CANCEL, j.id) }) { Icon(Icons.Filled.Delete, "Remove") }
                    }
                    Status.DONE -> {
                        IconButton(onClick = { open(j) }) { Icon(Icons.Filled.FolderOpen, "Open") }
                        IconButton(onClick = { share(j) }) { Icon(Icons.Filled.Share, "Share") }
                    }
                }
            }
        }
    }
}
