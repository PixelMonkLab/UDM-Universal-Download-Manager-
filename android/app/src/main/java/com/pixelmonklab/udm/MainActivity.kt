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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var bubbleOn by mutableStateOf(false)
    private var tab by mutableIntStateOf(0)
    private var firefoxOn by mutableStateOf(false)
    private var wantBubble = false
    private var update by mutableStateOf<Release?>(null)
    private var showUpdate by mutableStateOf(false)
    private var updateProgress by mutableStateOf(-1f)
    private var updateError by mutableStateOf<String?>(null)
    private var whatsNew by mutableStateOf<Pair<String, String>?>(null)
    private var showAbout by mutableStateOf(false)
    private var showLog by mutableStateOf(false)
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
        setContent { UdmTheme { Root(); Dialogs() } }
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
        if (showLog) AlertDialog(onDismissRequest = { showLog = false },
            title = { Text("Activity log") },
            text = { Text(ActivityLog.read(), Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 10.sp) },
            confirmButton = { TextButton(onClick = { showLog = false }) { Text("Close") } },
            dismissButton = { TextButton(onClick = {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, ActivityLog.read(2000)), "Share activity log"))
            }) { Text("Share") } })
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
        tab = i.getIntExtra("udm_tab", tab)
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

    // ======================= UI =======================

    @Composable
    private fun Root() {
        val jobs by Jobs.all.collectAsState()
        val active = jobs.count { it.active }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                    val items = listOf(
                        Triple("Home", Icons.Filled.Home, "tab_home"),
                        Triple("Downloads", Icons.Filled.Download, "tab_downloads"),
                        Triple("Settings", Icons.Filled.Settings, "tab_settings"),
                    )
                    items.forEachIndexed { i, (label, icon, tag) ->
                        NavigationBarItem(
                            selected = tab == i, onClick = { tab = i },
                            icon = {
                                if (i == 1 && active > 0) BadgedBox(badge = { Badge { Text("$active") } }) { Icon(icon, null) }
                                else Icon(icon, null)
                            },
                            label = { Text(label) },
                            modifier = Modifier.testTag(tag),
                            colors = NavigationBarItemDefaults.colors(indicatorColor = UdmBlue.copy(alpha = .16f),
                                selectedIconColor = UdmBlue, selectedTextColor = UdmBlue),
                        )
                    }
                }
            },
        ) { pad ->
            Box(Modifier.fillMaxSize().padding(bottom = pad.calculateBottomPadding())) {
                AnimatedContent(targetState = tab, label = "tab") { t ->
                    when (t) {
                        0 -> HomeTab(jobs)
                        1 -> DownloadsTab(jobs)
                        else -> SettingsTab()
                    }
                }
            }
        }
    }

    // ---------- Home ----------

    @Composable
    private fun HomeTab(jobs: List<Job>) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { Hero() }
            update?.let { r ->
                item {
                    Banner(Icons.Filled.SystemUpdate, UdmGreen, "UDM ${r.version} is available", "Tap to see what's new and update",
                        Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) { showUpdate = true }
                }
            }
            item { SectionTitle("Quick actions") }
            item { QuickActions() }
            val running = jobs.filter { it.active || it.status == Status.PAUSED }.take(3)
            if (running.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("In progress", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        TextButton(onClick = { tab = 1 }) { Text("See all") }
                    }
                }
                items(running, key = { it.id }) { JobCard(it, Modifier.padding(horizontal = 18.dp, vertical = 5.dp)) }
            }
            item { SectionTitle("Ways to download") }
            item { Tips() }
        }
    }

    @Composable
    private fun Hero() {
        var text by remember { mutableStateOf("") }
        val clip = remember { getSystemService(ClipboardManager::class.java) }
        Box(
            Modifier.fillMaxWidth()
                .background(Brush.linearGradient(listOf(Color(0xFF2F7DF6), Color(0xFF5B4CF0), Color(0xFF8B3FF2))),
                    RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp))
                .statusBarsPadding().padding(horizontal = 20.dp).padding(top = 14.dp, bottom = 26.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = .18f)),
                        contentAlignment = Alignment.Center) { Icon(Icons.Filled.Download, null, tint = Color.White) }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("UDM", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        Text("Universal Download Manager", color = Color.White.copy(alpha = .8f), style = MaterialTheme.typography.labelMedium)
                    }
                    if (update != null) IconButton(onClick = { showUpdate = true }) { Icon(Icons.Filled.SystemUpdate, "Update", tint = Color.White) }
                }
                Spacer(Modifier.height(22.dp))
                Text("What do you want to\ndownload today?", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp)
                Spacer(Modifier.height(16.dp))
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp) {
                    Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Link, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextField(
                            value = text, onValueChange = { text = it }, singleLine = true,
                            placeholder = { Text("Paste a link…", maxLines = 1) },
                            colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                            modifier = Modifier.weight(1f).testTag("home_link"),
                        )
                        if (text.isEmpty()) IconButton(onClick = {
                            val c = clip.primaryClip
                            if (c != null && c.itemCount > 0) text = c.getItemAt(0).coerceToText(this@MainActivity).toString()
                        }) { Icon(Icons.Filled.ContentPaste, "Paste", tint = UdmBlue) }
                        else FilledIconButton(onClick = {
                            val u = findUrl(text)
                            if (u != null) startActivity(PanelActivity.forUrl(this@MainActivity, u))
                            else BrowserActivity.open(this@MainActivity, "https://www.google.com/search?q=" + Uri.encode(text))
                            text = ""
                        }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = UdmBlue)) {
                            Icon(if (findUrl(text) != null) Icons.Filled.ArrowDownward else Icons.Filled.Search, "Go")
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SectionTitle(t: String) {
        Text(t, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 8.dp))
    }

    @Composable
    private fun QuickActions() {
        Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionTile(Icons.Filled.Language, "Browser", "Downloads go to UDM", Color(0xFF2F7DF6),
                    Modifier.weight(1f).testTag("open_browser")) { BrowserActivity.open(this@MainActivity) }
                ActionTile(Icons.Filled.TouchApp, "Floating ball", if (bubbleOn) "On, over every app" else "Tap to turn on",
                    Color(0xFF8B3FF2), Modifier.weight(1f).testTag("bubble_tile"), on = bubbleOn) { setBubble(!bubbleOn) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionTile(Icons.Filled.PlaylistPlay, "Playlist", "Download a whole playlist", Color(0xFF14A38B),
                    Modifier.weight(1f).testTag("tile_playlist")) { startActivity(PanelActivity.forMode(this@MainActivity, "playlist")) }
                ActionTile(Icons.Filled.PushPin, "Pinterest board", "Every pin of a board", Color(0xFFE60023),
                    Modifier.weight(1f).testTag("tile_board")) { startActivity(PanelActivity.forMode(this@MainActivity, "board")) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionTile(Icons.Filled.FiberManualRecord, "Record screen", "Videos without a link", Color(0xFFE5484D),
                    Modifier.weight(1f)) { Recording.start(this@MainActivity) }
                ActionTile(Icons.Filled.Public, "Firefox", if (firefoxOn) "On, catches downloads" else "Tap to turn on",
                    Color(0xFFF5862C), Modifier.weight(1f), on = firefoxOn) { setFirefox(!firefoxOn) }
            }
        }
    }

    @Composable
    private fun ActionTile(icon: ImageVector, title: String, sub: String, tint: Color, modifier: Modifier = Modifier,
                           on: Boolean? = null, onClick: () -> Unit) {
        Surface(onClick = onClick, modifier = modifier.height(128.dp), shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, if (on == true) tint.copy(alpha = .6f) else MaterialTheme.colorScheme.outline.copy(alpha = .25f))) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(tint.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
                        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    if (on != null) Box(Modifier.size(10.dp).clip(CircleShape).background(if (on) UdmGreen else MaterialTheme.colorScheme.outline.copy(alpha = .4f)))
                }
                Spacer(Modifier.weight(1f))
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, lineHeight = 15.sp)
            }
        }
    }

    @Composable
    private fun Tips() {
        Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Tip(Icons.Filled.Share, "Share → Download with UDM", "In any app: Share, then pick UDM. You get the quality list right there.")
            Tip(Icons.Filled.TouchApp, "Floating ball", "Copy a link anywhere and tap the ball, like AssistiveTouch.")
            Tip(Icons.Filled.PlaylistPlay, "Playlists & Pinterest boards", "Paste the link: tick what you want and download all at once.")
            Tip(Icons.Filled.Bolt, "Quick Settings tile", "Pull down the shade → edit → add \"UDM download\".")
        }
    }

    @Composable
    private fun Tip(icon: ImageVector, title: String, text: String) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = UdmBlue)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(title, fontWeight = FontWeight.Medium)
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    @Composable
    private fun Banner(icon: ImageVector, tint: Color, title: String, sub: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
        Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = tint.copy(alpha = .13f)) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = tint)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold)
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Filled.ChevronRight, null, tint = tint)
            }
        }
    }

    // ---------- Downloads ----------

    @Composable
    private fun DownloadsTab(jobs: List<Job>) {
        var filter by remember { mutableIntStateOf(0) }
        val shown = when (filter) {
            1 -> jobs.filter { it.status != Status.DONE }
            2 -> jobs.filter { it.status == Status.DONE }
            else -> jobs
        }
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Downloads", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (jobs.any { it.status == Status.DONE }) TextButton(onClick = { Jobs.clearFinished() }) { Text("Clear finished") }
            }
            Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All" to jobs.size, "Active" to jobs.count { it.status != Status.DONE }, "Finished" to jobs.count { it.status == Status.DONE })
                    .forEachIndexed { i, (t, n) ->
                        FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text("$t  $n") }, shape = RoundedCornerShape(50),
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = UdmBlue, selectedLabelColor = Color.White))
                    }
            }
            if (shown.isEmpty()) {
                Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Box(Modifier.size(96.dp).clip(CircleShape).background(Brush.linearGradient(listOf(UdmBlue.copy(.18f), UdmViolet.copy(.18f)))),
                        contentAlignment = Alignment.Center) { Icon(Icons.Filled.CloudDownload, null, tint = UdmBlue, modifier = Modifier.size(44.dp)) }
                    Spacer(Modifier.height(16.dp))
                    Text(if (jobs.isEmpty()) "No downloads yet" else "Nothing here", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("Share a link to UDM from any app, or copy it and tap the floating ball.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            } else LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(shown, key = { it.id }) { JobCard(it) }
            }
        }
    }

    @Composable
    private fun JobCard(j: Job, modifier: Modifier = Modifier) {
        val prog by animateFloatAsState(j.progress.coerceIn(0f, 1f), label = "p")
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
        Surface(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface,
            onClick = { if (j.status == Status.DONE) open(j) }) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 84.dp, height = 56.dp).clip(RoundedCornerShape(14.dp))
                        .background(Brush.linearGradient(listOf(UdmBlue.copy(.20f), UdmViolet.copy(.20f)))), contentAlignment = Alignment.Center) {
                        if (j.thumbnail != null) AsyncImage(j.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Icon(when {
                            j.audio != null -> Icons.Filled.MusicNote
                            j.kind == "recording" -> Icons.Filled.Videocam
                            j.choiceLabel == "Picture" -> Icons.Filled.Image
                            j.kind == "file" -> Icons.Filled.InsertDriveFile
                            else -> Icons.Filled.Movie
                        }, null, tint = UdmBlue)
                        if (j.status == Status.DONE) Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).size(18.dp).clip(CircleShape).background(UdmGreen),
                            contentAlignment = Alignment.Center) { Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(12.dp)) }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(j.fileName ?: j.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(3.dp))
                        Text(label, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        j.album?.let { Text("📁 $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                    }
                }
                if (j.status != Status.DONE && j.status != Status.ERROR) {
                    Spacer(Modifier.height(10.dp))
                    if (j.status == Status.RUNNING && j.progress <= 0f)
                        LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)), color = UdmBlue)
                    else LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                        color = if (j.status == Status.PAUSED) UdmAmber else UdmBlue, trackColor = MaterialTheme.colorScheme.surfaceVariant)
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                    val ctx = this@MainActivity
                    when (j.status) {
                        Status.RUNNING, Status.QUEUED -> {
                            SmallAction(Icons.Filled.Pause, "Pause") { DownloadService.send(ctx, DownloadService.ACTION_PAUSE, j.id) }
                            SmallAction(Icons.Filled.Close, "Cancel") { DownloadService.send(ctx, DownloadService.ACTION_CANCEL, j.id) }
                        }
                        Status.PAUSED -> {
                            SmallAction(Icons.Filled.PlayArrow, "Resume") { DownloadService.send(ctx, DownloadService.ACTION_RESUME, j.id) }
                            SmallAction(Icons.Filled.Close, "Cancel") { DownloadService.send(ctx, DownloadService.ACTION_CANCEL, j.id) }
                        }
                        Status.ERROR -> {
                            SmallAction(Icons.Filled.Refresh, "Retry") { DownloadService.send(ctx, DownloadService.ACTION_RESUME, j.id) }
                            SmallAction(Icons.Filled.Delete, "Remove") { DownloadService.send(ctx, DownloadService.ACTION_CANCEL, j.id) }
                        }
                        Status.DONE -> {
                            SmallAction(Icons.Filled.PlayArrow, "Open") { open(j) }
                            SmallAction(Icons.Filled.Share, "Share") { share(j) }
                            SmallAction(Icons.Filled.Delete, "Remove from list") { Jobs.remove(j.id) }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SmallAction(icon: ImageVector, label: String, onClick: () -> Unit) {
        TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 10.dp)) {
            Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }

    // ---------- Settings ----------

    @Composable
    private fun SettingsTab() {
        val uri = LocalUriHandler.current
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text("Settings", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
            Group("Download from any app") {
                SwitchRow(Icons.Filled.TouchApp, "Floating ball", "AssistiveTouch-style ball over every app", bubbleOn,
                    Modifier.testTag("bubble_switch")) { setBubble(it) }
                SwitchRow(Icons.Filled.Public, "Catch Firefox downloads", "With the UDM add-on in Firefox for Android", firefoxOn,
                    Modifier.testTag("firefox_switch")) { setFirefox(it) }
                if (firefoxOn) LinkRow(Icons.AutoMirrored.Filled.OpenInNew, "Get the add-on in Firefox") {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://addons.mozilla.org/android/addon/udm-download-manager/")).setPackage("org.mozilla.firefox")
                    try { startActivity(i) } catch (_: ActivityNotFoundException) {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=org.mozilla.firefox")))
                    }
                }
                LinkRow(Icons.Filled.FiberManualRecord, "Record the screen", "For your own videos that have no link") { Recording.start(this@MainActivity) }
            }
            Group("Updates") {
                LinkRow(Icons.Filled.SystemUpdate, "Check for updates", "You have ${BuildConfig.VERSION_NAME}") { checkNow() }
                LinkRow(Icons.Filled.Bolt, "Update video engine", "Engine ${Engine.engineVersion(this@MainActivity)} · updates itself daily") { updateEngine() }
                LinkRow(Icons.Filled.History, "Activity log", "What UDM did in the background") { showLog = true }
            }
            Group("About") {
                LinkRow(Icons.Outlined.Info, "About UDM", "Version ${BuildConfig.VERSION_NAME}") { showAbout = true }
                LinkRow(Icons.Outlined.Gavel, "Terms of use") { uri.openUri(REPO_FILES + "TERMS.md") }
                LinkRow(Icons.Outlined.Lock, "Privacy policy", "UDM collects nothing") { uri.openUri(REPO_FILES + "PRIVACY.md") }
                LinkRow(Icons.Filled.Code, "Open source (GPL-3.0)") { uri.openUri(REPO_FILES + "LICENSE") }
            }
            Text("Only download content you own or have permission to save.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        }
    }

    @Composable
    private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = UdmBlue,
            modifier = Modifier.padding(start = 24.dp, top = 18.dp, bottom = 8.dp))
        Surface(Modifier.padding(horizontal = 16.dp).fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
            Column(content = content)
        }
    }

    @Composable
    private fun SwitchRow(icon: ImageVector, title: String, sub: String, on: Boolean, modifier: Modifier = Modifier, change: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth().clickable { change(!on) }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            RowIcon(icon)
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Medium)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = on, onCheckedChange = change, modifier = modifier,
                colors = SwitchDefaults.colors(checkedTrackColor = UdmBlue))
        }
    }

    @Composable
    private fun LinkRow(icon: ImageVector, title: String, sub: String? = null, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            RowIcon(icon)
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Medium)
                if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    @Composable
    private fun RowIcon(icon: ImageVector) {
        Box(Modifier.padding(end = 14.dp).size(38.dp).clip(RoundedCornerShape(12.dp)).background(UdmBlue.copy(alpha = .12f)),
            contentAlignment = Alignment.Center) { Icon(icon, null, tint = UdmBlue, modifier = Modifier.size(20.dp)) }
    }
}
