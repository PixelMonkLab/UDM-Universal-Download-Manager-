package com.pixelmonklab.udm

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * UDM's own browser. Every download you start here goes to UDM, video streams on the page are
 * detected (like the desktop add-on) and a "Download this video" button appears. Logins made here
 * are used for downloads, so Instagram/Facebook/X videos that need an account work.
 */
class BrowserActivity : ComponentActivity() {
    companion object {
        const val HOME = "https://www.google.com/"
        private val MEDIA = Regex("""\.(m3u8|mpd|mp4|webm|mkv|mov|m4a|mp3|flv)(\?|$|#)""", RegexOption.IGNORE_CASE)
        private val SKIP = Regex("""\.(ts|m4s|aac)(\?|$)|/segment|/seg-|/frag|init\.mp4|range=|bytestart=|/chunk""", RegexOption.IGNORE_CASE)

        fun open(ctx: Context, url: String? = null) = ctx.startActivity(
            Intent(ctx, BrowserActivity::class.java).apply { if (url != null) data = Uri.parse(url) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private lateinit var web: WebView
    private var address by mutableStateOf("")
    private var pageTitle by mutableStateOf("")
    private var loading by mutableIntStateOf(0)
    private var canBack by mutableStateOf(false)
    private var canForward by mutableStateOf(false)
    private val found = mutableStateListOf<String>()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = Client()
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, p: Int) { loading = if (p >= 100) 0 else p }
                override fun onReceivedTitle(view: WebView, title: String?) { pageTitle = title.orEmpty() }
            }
            setDownloadListener { url, ua, cd, mime, length -> catchDownload(url, ua, cd, mime, length) }
            setOnLongClickListener { longPress() }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
        })
        val start = intent?.dataString ?: savedInstanceState?.getString("url") ?: HOME
        web.loadUrl(start)
        address = start
        setContent { UdmTheme { Screen() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { web.loadUrl(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("url", web.url)
    }

    override fun onPause() { super.onPause(); CookieManager.getInstance().flush() }

    override fun onDestroy() { web.destroy(); super.onDestroy() }

    private inner class Client : WebViewClient() {
        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (Uri.parse(url).host != Uri.parse(address).host || url != address) found.clear()
            address = url
            canBack = view.canGoBack(); canForward = view.canGoForward()
        }

        override fun onPageFinished(view: WebView, url: String) {
            address = url
            canBack = view.canGoBack(); canForward = view.canGoForward()
            CookieManager.getInstance().flush()
            // Direct <video>/<audio> addresses on the page (blob: players are caught through their network requests).
            view.evaluateJavascript(
                "(function(){var o=[];document.querySelectorAll('video,audio,video source,audio source').forEach(function(v){" +
                    "var s=v.currentSrc||v.src;if(s&&s.indexOf('http')==0)o.push(s)});return o.join('\\n')})()"
            ) { r -> r?.trim('"')?.split("\\n")?.filter { it.startsWith("http") }?.forEach { addFound(it) } }
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val u = request.url
            if (u.scheme == "http" || u.scheme == "https") return false
            // intent:, market:, whatsapp: ... open in the right app
            return runCatching {
                startActivity(if (u.scheme == "intent") Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME)
                    else Intent(Intent.ACTION_VIEW, u))
                true
            }.getOrDefault(true)
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (MEDIA.containsMatchIn(url) && !SKIP.containsMatchIn(url)) runOnUiThread { addFound(url) }
            return null
        }
    }

    private fun addFound(url: String) {
        if (url in found) return
        // a master playlist is better than its variants; keep the list short
        found.add(url)
        if (found.size > 30) found.removeAt(0)
    }

    private fun catchDownload(url: String, ua: String?, cd: String?, mime: String?, length: Long) {
        if (!url.startsWith("http")) {
            Toast.makeText(this, "This download is made inside the page and can't be caught. Use \"Download this video\" instead.", Toast.LENGTH_LONG).show()
            return
        }
        val name = URLUtil.guessFileName(url, cd, mime)
        DownloadService.enqueue(this, Job(
            url = url, title = name, choiceLabel = mime?.substringAfter('/')?.uppercase()?.take(8) ?: "File",
            format = "", kind = "file", referer = web.url, cookie = Cookies.header(url), userAgent = ua,
            sizeBytes = if (length > 0) length else 0, fileName = name,
        ))
        Toast.makeText(this, "Downloading in UDM: $name", Toast.LENGTH_SHORT).show()
    }

    private fun longPress(): Boolean {
        val hit = web.hitTestResult
        val link = when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                val msg = web.handler.obtainMessage()
                web.requestFocusNodeHref(msg)
                msg.data.getString("url") ?: hit.extra
            }
            WebView.HitTestResult.IMAGE_TYPE -> hit.extra
            else -> null
        } ?: return false
        if (!link.startsWith("http")) return false
        AlertDialog.Builder(this)
            .setTitle(link.take(120))
            .setItems(arrayOf("Find video at this link", "Download this file with UDM", "Open link", "Copy link")) { _, i ->
                when (i) {
                    0 -> startActivity(PanelActivity.forUrl(this, link).putExtra(PanelActivity.EXTRA_REFERER, web.url))
                    1 -> catchDownload(link, web.settings.userAgentString, null, null, 0)
                    2 -> web.loadUrl(link)
                    3 -> getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("link", link))
                }
            }.show()
        return true
    }

    private fun go(text: String) {
        val t = text.trim()
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.contains('.') && !t.contains(' ') -> "https://$t"
            else -> "https://www.google.com/search?q=" + Uri.encode(t)
        }
        web.loadUrl(url)
    }

    private fun downloadVideo() {
        val page = web.url ?: return
        startActivity(PanelActivity.forUrl(this, page)
            .putExtra(PanelActivity.EXTRA_REFERER, page)
            .putExtra(PanelActivity.EXTRA_TITLE, pageTitle)
            .putStringArrayListExtra(PanelActivity.EXTRA_STREAMS, ArrayList(found)))
    }

    @Composable
    private fun Screen() {
        Column(Modifier.fillMaxSize()) {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
                Column(Modifier.statusBarsPadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { finish() }) { Icon(Icons.Filled.Close, "Close browser") }
                        var edit by remember(address) { mutableStateOf(address) }
                        TextField(
                            value = edit,
                            onValueChange = { edit = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium,
                            shape = RoundedCornerShape(24.dp),
                            colors = TextFieldDefaults.colors(
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { go(edit) }),
                            modifier = Modifier.weight(1f).height(52.dp).testTag("address"),
                        )
                        IconButton(onClick = { web.reload() }) { Icon(Icons.Filled.Refresh, "Reload") }
                    }
                    if (loading in 1..99) LinearProgressIndicator(progress = { loading / 100f }, Modifier.fillMaxWidth())
                }
            }
            Box(Modifier.weight(1f)) {
                AndroidView(factory = { web }, modifier = Modifier.fillMaxSize())
                AnimatedVisibility(
                    visible = found.isNotEmpty(),
                    enter = slideInVertically { it }, exit = slideOutVertically { it },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                ) {
                    ExtendedFloatingActionButton(
                        onClick = { downloadVideo() },
                        containerColor = UdmBlue, contentColor = Color.White,
                        icon = { Icon(Icons.Filled.Download, null) },
                        text = { Text(if (found.size > 1) "Download this video (${found.size})" else "Download this video") },
                        modifier = Modifier.testTag("download_video"),
                    )
                }
            }
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { web.goBack() }, enabled = canBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    IconButton(onClick = { web.goForward() }, enabled = canForward) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "Forward") }
                    IconButton(onClick = { web.loadUrl(HOME) }) { Icon(Icons.Filled.Home, "Home") }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { downloadVideo() }) { Icon(Icons.Filled.Download, "Find video on this page", tint = UdmBlue) }
                }
            }
        }
    }
}
