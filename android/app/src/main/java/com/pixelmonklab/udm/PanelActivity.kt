package com.pixelmonklab.udm

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Job as CJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface PanelState {
    data object NeedLink : PanelState
    data class Loading(val url: String) : PanelState
    data class Ready(val info: MediaInfo) : PanelState
    data class Failed(val url: String, val message: String) : PanelState
    data class Added(val title: String) : PanelState
}

/**
 * The "Download this video" panel. It slides up over whatever app you're in
 * (Instagram, YouTube, a browser...) and shows the video's name, length and quality list.
 */
class PanelActivity : ComponentActivity() {
    companion object {
        const val EXTRA_FROM = "from"
        const val FROM_CLIPBOARD = "clipboard"
        const val EXTRA_URL = "udm_url"
        const val EXTRA_AUTO = "udm_auto"
        const val EXTRA_REFERER = "udm_referer"
        const val EXTRA_TITLE = "udm_title"
        const val EXTRA_STREAMS = "udm_streams"
        const val EXTRA_MODE = "udm_mode"        // "playlist" / "board": the Playlist / Board buttons

        fun forMode(ctx: Context, mode: String) = Intent(ctx, PanelActivity::class.java)
            .putExtra(EXTRA_MODE, mode)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        fun fromClipboard(ctx: Context) = Intent(ctx, PanelActivity::class.java)
            .putExtra(EXTRA_FROM, FROM_CLIPBOARD)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        fun forUrl(ctx: Context, url: String) = Intent(ctx, PanelActivity::class.java)
            .putExtra(EXTRA_URL, url)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    private var state by mutableStateOf<PanelState>(PanelState.NeedLink)
    private var terms by mutableStateOf(true)
    private var waitingForClipboard = false
    private var autoDownload = false
    private var probeJob: CJob? = null
    private var referer: String? = null
    private var pageTitle: String? = null
    private var streams: List<String> = emptyList()
    private var mode by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        terms = Prefs.termsAccepted(this)
        setContent { UdmTheme { Panel() } }
        if (terms) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (terms) handle(intent)
    }

    private fun handle(i: Intent) {
        autoDownload = BuildConfig.DEBUG && i.getBooleanExtra(EXTRA_AUTO, false)
        referer = i.getStringExtra(EXTRA_REFERER)
        pageTitle = i.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
        streams = i.getStringArrayListExtra(EXTRA_STREAMS).orEmpty()
        mode = i.getStringExtra(EXTRA_MODE).orEmpty()
        val url = findUrl(i.getStringExtra(EXTRA_URL))
            ?: (if (i.action == Intent.ACTION_VIEW) i.dataString else null)
            ?: findUrl(i.getStringExtra(Intent.EXTRA_TEXT))
            ?: findUrl(i.getStringExtra(Intent.EXTRA_SUBJECT))
        when {
            url != null -> start(url)
            i.getStringExtra(EXTRA_FROM) == FROM_CLIPBOARD -> {
                // Android only lets the app that's in front read the clipboard, so wait until our panel has focus.
                waitingForClipboard = true
                state = PanelState.Loading("")
                if (hasWindowFocus()) readClipboard()
            }
            else -> state = PanelState.NeedLink
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && waitingForClipboard) readClipboard()
    }

    private fun readClipboard() {
        waitingForClipboard = false
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this) else null
        val url = findUrl(text)
        if (url != null) start(url) else state = PanelState.NeedLink
    }

    private fun start(url: String) {
        probeJob?.cancel()
        state = PanelState.Loading(url)
        probeJob = lifecycleScope.launch {
            var firstError: Throwable? = null
            var info: MediaInfo? = try {
                Engine.probe(this@PanelActivity, url, referer, asList = mode.isNotEmpty())
            } catch (e: Throwable) { android.util.Log.w("UDM", "probe failed: $url", e); firstError = e; null }
            // The site itself isn't supported: use the video streams the browser saw on the page instead.
            if (info == null || (info.choices.isEmpty() && info.list == null)) {
                val ordered = streams.sortedBy { s ->
                    when {
                        s.contains(".m3u8", true) && s.contains("master", true) -> 0
                        s.contains(".m3u8", true) || s.contains(".mpd", true) -> 1
                        else -> 2
                    }
                }.take(4)
                for (s in ordered) {
                    val got = runCatching { Engine.probe(this@PanelActivity, s, referer ?: url) }.getOrNull()
                    if (got != null && got.choices.isNotEmpty()) {
                        info = got.copy(title = pageTitle ?: got.title, thumbnail = got.thumbnail)
                        break
                    }
                }
            }
            state = when {
                info != null && (info.choices.isNotEmpty() || info.list != null) -> PanelState.Ready(info)
                firstError != null -> PanelState.Failed(url, friendly(firstError))
                info != null -> PanelState.Failed(url, "The site didn't hand over this video. It may want you to be logged in.")
                else -> PanelState.Failed(url, "No downloadable video was found on this page.")
            }
            if (autoDownload) (state as? PanelState.Ready)?.let { r ->
                val l = r.info.list
                if (l != null) downloadList(l, l.items, "best", l.kind == "playlist")
                else download(r.info, r.info.choices.last { c -> c.audio == null })
            }
        }
    }

    private fun friendly(e: Throwable): String = Errors.friendly(e.message.orEmpty())

    private fun download(info: MediaInfo, c: Choice) {
        if (c.fileUrl != null) {
            val picture = c.label == "Picture"
            val ext = Regex("""\.(jpe?g|png|gif|webp|avif|mp4|webm|mov)(\?|$)""").find(c.fileUrl.lowercase())?.groupValues?.get(1)
                ?: if (picture) "jpg" else "mp4"
            val base = info.title.replace(Regex("""[\\/:*?"<>|]"""), "_").take(100).ifBlank { if (picture) "Picture" else "Video" }
            DownloadService.enqueue(this, Job(url = c.fileUrl, title = info.title, thumbnail = info.thumbnail,
                choiceLabel = c.label, format = "", kind = "file", fileName = "$base.$ext", referer = info.url))
            state = PanelState.Added(info.title)
            lifecycleScope.launch { delay(1100); finish() }
            return
        }
        Prefs.setLastChoice(this, c.label)
        DownloadService.enqueue(this, Job(
            url = info.url, title = info.title, thumbnail = info.thumbnail,
            choiceLabel = c.label, format = c.format, audio = c.audio, sizeBytes = c.sizeBytes,
            referer = referer?.takeIf { it != info.url },
        ))
        state = PanelState.Added(info.title)
        lifecycleScope.launch { delay(1100); finish() }
    }

    @Composable
    private fun Panel() {
        Box(
            Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { finish() },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null) {}.testTag("panel"),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
            ) {
                Column(Modifier.navigationBarsPadding().padding(20.dp)) {
                    Box(Modifier.align(Alignment.CenterHorizontally).width(40.dp).height(4.dp)
                        .clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.outline))
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(UdmBlue), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Download, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Text("Download with UDM", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(16.dp))
                    if (!terms) {
                        TermsText()
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { finish() }) { Text("Quit") }
                            Spacer(Modifier.width(8.dp))
                            Button(onClick = { Prefs.acceptTerms(this@PanelActivity); terms = true; handle(intent) }) { Text("I agree") }
                        }
                        return@Column
                    }
                    AnimatedContent(targetState = state, label = "panel") { s ->
                        when (s) {
                            is PanelState.NeedLink -> NeedLink()
                            is PanelState.Loading -> Loading(s.url)
                            is PanelState.Failed -> Failed(s)
                            is PanelState.Ready -> if (s.info.list != null) ListPanel(s.info, s.info.list) else Ready(s.info)
                            is PanelState.Added -> Added(s.title)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun NeedLink() {
        var text by remember { mutableStateOf("") }
        Column {
            Text(when (mode) {
                    "playlist" -> "Paste a playlist link (YouTube, Bilibili, Vimeo, SoundCloud, a channel…). UDM lists all its videos; tick the ones you want."
                    "board" -> "Paste the link of a Pinterest board. UDM lists every pin, videos and pictures; tick the ones you want."
                    else -> "Copy a video's link (Share → Copy link) in any app, then tap the UDM ball. Or paste it here:"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                placeholder = { Text("https://…") }, modifier = Modifier.fillMaxWidth().testTag("link"),
                trailingIcon = {
                    Icon(Icons.Filled.ContentPaste, "Paste", Modifier.clickable {
                        val clip = getSystemService(ClipboardManager::class.java).primaryClip
                        if (clip != null && clip.itemCount > 0) text = clip.getItemAt(0).coerceToText(this@PanelActivity).toString()
                    })
                },
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = { findUrl(text)?.let { start(it) } }, enabled = findUrl(text) != null,
                modifier = Modifier.fillMaxWidth()) {
                Text(when (mode) { "playlist" -> "Show the playlist"; "board" -> "Show the board"; else -> "Find video" })
            }
            RecordInstead()
        }
    }

    /** For videos without a link: record the screen with its sound instead. */
    @Composable
    private fun RecordInstead() {
        TextButton(onClick = { finish(); Recording.start(this@PanelActivity) }, modifier = Modifier.testTag("record")) {
            Icon(Icons.Filled.FiberManualRecord, null, tint = UdmRed, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("No link? Record the screen instead")
        }
    }

    @Composable
    private fun Loading(url: String) {
        Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Getting video info…", fontWeight = FontWeight.Medium)
                if (url.isNotEmpty()) Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    @Composable
    private fun Failed(s: PanelState.Failed) {
        Column {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.ErrorOutline, null, tint = UdmRed)
                Spacer(Modifier.width(10.dp))
                Text(s.message, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(14.dp))
            val needsLogin = s.message.contains("logged in")
            if (needsLogin) {
                Text("Log in to the site once in UDM's browser; UDM then uses that login for downloads.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
            }
            Engine.playlistOf(s.url)?.let { pl ->
                TextButton(onClick = { start(pl) }) { Text("Show the whole playlist instead") }
            }
            RecordInstead()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { state = PanelState.NeedLink }) { Text("Other link") }
                Spacer(Modifier.width(8.dp))
                if (needsLogin) {
                    Button(onClick = { BrowserActivity.open(this@PanelActivity, s.url); finish() }) { Text("Log in") }
                } else {
                    Button(onClick = { start(s.url) }) { Text("Try again") }
                }
            }
        }
    }

    @Composable
    private fun Added(title: String) {
        Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CheckCircle, null, tint = UdmGreen, modifier = Modifier.size(30.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Downloading", fontWeight = FontWeight.SemiBold)
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    private fun safe(n: String) = n.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().take(100)

    /** Downloads the ticked items of a playlist / board: videos in the chosen quality, pictures full size. */
    private fun downloadList(list: MediaList, picked: List<ListItem>, quality: String, numbered: Boolean) {
        val width = maxOf(2, (picked.maxOfOrNull { it.n } ?: 1).toString().length)
        val t0 = System.currentTimeMillis()
        picked.forEachIndexed { i, it ->
            val num = it.n.toString().padStart(width, '0')
            val base = safe(it.title).ifEmpty { "${safe(list.title)} $num" }
            val prefix = if (numbered) "$num - " else ""
            val job = if (it.picture) {
                val ext = Regex("""\.(jpe?g|png|gif|webp|avif)(\?|$)""").find(it.url.lowercase())?.groupValues?.get(1) ?: "jpg"
                Job(url = it.url, title = it.title.ifEmpty { base }, thumbnail = it.thumbnail, choiceLabel = "Picture",
                    format = "", kind = "file", fileName = "$prefix$base.$ext", referer = it.page, album = list.title,
                    created = t0 + i)
            } else {
                val audio = quality == "mp3"
                val h = quality.toIntOrNull()
                Job(url = it.url, title = it.title.ifEmpty { base }, thumbnail = it.thumbnail,
                    choiceLabel = if (audio) "Audio MP3" else if (h != null) "${h}p" else "Best",
                    format = when { audio -> "ba/b"; h != null -> "bv*[height<=$h]+ba/b[height<=$h]"; else -> "bv*+ba/b" },
                    audio = if (audio) "mp3" else null,
                    fileName = if (numbered) "$prefix$base" else null, album = list.title, created = t0 + i)
            }
            Jobs.add(job)
        }
        DownloadService.send(this, DownloadService.ACTION_KICK)
        state = PanelState.Added("${picked.size} items from “${list.title}”")
        lifecycleScope.launch { delay(1300); finish() }
    }

    @Composable
    private fun ListPanel(info: MediaInfo, list: MediaList) {
        // a link to one video inside a playlist: only that one is ticked
        val ticked = remember(list) { mutableStateMapOf<Int, Boolean>().apply { list.items.forEach { put(it.n, list.focus == null || it.n == list.focus) } } }
        var filter by remember(list) { mutableStateOf(0) }          // 0 all, 1 videos, 2 pictures
        var quality by remember(list) { mutableStateOf("best") }
        var numbered by remember(list) { mutableStateOf(list.kind == "playlist") }
        val shown = list.items.filter { filter == 0 || (filter == 1 && !it.picture) || (filter == 2 && it.picture) }
        val picked = list.items.filter { ticked[it.n] == true }
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                    if (info.thumbnail != null) AsyncImage(info.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(list.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("title"))
                    val what = when (list.kind) { "board" -> "Pinterest board"; "playlist" -> "Playlist"; else -> "Post" }
                    Text(listOfNotNull(what, if (list.videos > 0) "${list.videos} videos" else null,
                        if (list.pictures > 0) "${list.pictures} pictures" else null).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            list.focus?.let { f ->
                Text("This link is item $f of a playlist with ${list.items.size} items. Only it is ticked; tap All to get them all.",
                    style = MaterialTheme.typography.bodySmall, color = UdmBlue, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${picked.size} of ${list.items.size} selected", style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f).testTag("selected_count"))
                TextButton(onClick = { shown.forEach { ticked[it.n] = true } }) { Text("All") }
                TextButton(onClick = { list.items.forEach { ticked[it.n] = false } }) { Text("None") }
            }
            if (list.videos > 0 && list.pictures > 0) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Everything", "Videos", "Pictures").forEachIndexed { i, t ->
                    FilterChip(selected = filter == i, onClick = {
                        filter = i
                        list.items.forEach { ticked[it.n] = i == 0 || (i == 1 && !it.picture) || (i == 2 && it.picture) }
                    }, label = { Text(t) })
                }
            }
            LazyColumn(Modifier.heightIn(max = 300.dp).testTag("items")) {
                items(shown, key = { it.n }) { it ->
                    Row(Modifier.fillMaxWidth().clickable { ticked[it.n] = ticked[it.n] != true }.padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = ticked[it.n] == true, onCheckedChange = { v -> ticked[it.n] = v })
                        Box(Modifier.width(64.dp).height(44.dp).clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)) {
                            if (it.thumbnail != null) AsyncImage(it.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            Icon(if (it.picture) Icons.Filled.Image else Icons.Filled.PlayCircle, null, tint = Color.White,
                                modifier = Modifier.align(Alignment.BottomStart).padding(2.dp).size(14.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(it.title.ifEmpty { (if (it.picture) "Picture " else "Video ") + it.n }, maxLines = 2,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            val extra = if (it.picture) it.size else duration(it.durationSec)
                            if (extra.isNotEmpty()) Text(extra, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (picked.any { !it.picture }) {
                Spacer(Modifier.height(8.dp))
                Text("Videos in", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("best" to "Best", "1080" to "1080p", "720" to "720p", "480" to "480p", "mp3" to "Audio MP3").forEach { (v, t) ->
                        FilterChip(selected = quality == v, onClick = { quality = v }, label = { Text(t) })
                    }
                }
            }
            if (list.kind == "playlist") Row(Modifier.clickable { numbered = !numbered }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = numbered, onCheckedChange = { numbered = it })
                Text("Number files in playlist order", style = MaterialTheme.typography.bodySmall)
            }
            Text("Saved in an album called “${list.title}”" + (if (list.pictures > 0) " · pictures in full size" else ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Button(onClick = { downloadList(list, picked, quality, numbered) }, enabled = picked.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().testTag("download")) {
                Icon(Icons.Filled.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text("Download ${picked.size} item" + if (picked.size == 1) "" else "s")
            }
        }
    }

    @Composable
    private fun Ready(info: MediaInfo) {
        val remembered = Prefs.lastChoice(this)
        var picked by remember(info) {
            mutableStateOf(info.choices.firstOrNull { it.label == remembered } ?: info.choices.first())
        }
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(112.dp).height(64.dp).clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)) {
                    if (info.thumbnail != null) AsyncImage(info.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (info.durationSec > 0) Text(duration(info.durationSec), color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                            .background(Color(0xAA000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(info.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("title"))
                    Text(listOfNotNull(info.site, info.uploader).joinToString(" · "), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            info.playlistUrl?.let { pl ->
                TextButton(onClick = { start(pl) }, modifier = Modifier.testTag("whole_playlist")) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text("This video is in a playlist: show the whole playlist")
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(if (info.choices.any { it.fileUrl != null }) "Download" else "Quality",
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            LazyColumn(Modifier.heightIn(max = 300.dp)) {
                items(info.choices, key = { it.label }) { c ->
                    val sel = c == picked
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
                            .border(1.dp, if (sel) UdmBlue else MaterialTheme.colorScheme.outline.copy(alpha = .5f), RoundedCornerShape(12.dp))
                            .background(if (sel) UdmBlue.copy(alpha = .10f) else Color.Transparent)
                            .clickable { picked = c }.padding(horizontal = 8.dp, vertical = 4.dp).testTag("choice_${c.label}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = sel, onClick = { picked = c })
                        if (c.audio != null) { Icon(Icons.Filled.MusicNote, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)) }
                        Column(Modifier.weight(1f)) {
                            Text(c.label, fontWeight = FontWeight.SemiBold)
                            Text(c.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val size = bytes(c.sizeBytes)
                        if (size.isNotEmpty()) Text("~$size", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp))
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    startActivity(Intent(this@PanelActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    finish()
                }) { Text("Open UDM") }
                Spacer(Modifier.weight(1f))
                Button(onClick = { download(info, picked) }, modifier = Modifier.testTag("download")) {
                    Icon(Icons.Filled.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Download")
                }
            }
        }
    }
}
