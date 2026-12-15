package com.pixelmonklab.udm

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import java.util.Locale

val UdmBlue = Color(0xFF2F7DF6)
val UdmViolet = Color(0xFF7B3FF2)
val UdmGreen = Color(0xFF22B573)
val UdmRed = Color(0xFFE5484D)
val UdmAmber = Color(0xFFF5A524)

private val Dark = darkColorScheme(
    primary = UdmBlue, onPrimary = Color.White, secondary = UdmViolet,
    background = Color(0xFF0F1420), surface = Color(0xFF161C2B), surfaceVariant = Color(0xFF1E2638),
    surfaceContainer = Color(0xFF1A2131), surfaceContainerHigh = Color(0xFF1E2638),
    onBackground = Color(0xFFE8ECF4), onSurface = Color(0xFFE8ECF4), onSurfaceVariant = Color(0xFF9AA5BD),
    outline = Color(0xFF34405A),
)
private val Light = lightColorScheme(
    primary = UdmBlue, onPrimary = Color.White, secondary = UdmViolet,
    background = Color(0xFFF5F7FB), surface = Color.White, surfaceVariant = Color(0xFFEAEFF7),
    surfaceContainer = Color(0xFFF0F3F9), surfaceContainerHigh = Color(0xFFEAEFF7),
    onSurfaceVariant = Color(0xFF5B6680), outline = Color(0xFFCBD3E1),
)

@Composable
fun UdmTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

fun bytes(n: Long): String {
    if (n <= 0) return ""
    val u = listOf("B", "KB", "MB", "GB", "TB")
    var v = n.toDouble(); var i = 0
    while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
    return if (i <= 1) String.format(Locale.US, "%.0f %s", v, u[i]) else String.format(Locale.US, "%.1f %s", v, u[i])
}

fun duration(sec: Long): String {
    if (sec <= 0) return ""
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

private val URL_RE = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)

/** Finds the first web link in shared or copied text ("Check this out https://..."). */
fun findUrl(text: CharSequence?): String? =
    text?.let { URL_RE.find(it)?.value?.trimEnd('.', ',', ')', ']', '!', '?') }

const val REPO_FILES = "https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/blob/main/"

/** The short "use UDM lawfully" agreement shown on first start (full text: TERMS.md). */
@Composable
fun TermsText() {
    val uri = LocalUriHandler.current
    Column {
        Text("UDM is a free, open-source tool. You decide what you download with it, and you are responsible " +
            "for following the law where you live and the rules of the websites you use.")
        Spacer(Modifier.height(8.dp))
        listOf(
            "Only download content you own, that is free to download (public domain, Creative Commons, offered for download), or that you have the owner's permission to save.",
            "Don't share, sell or re-upload other people's work. Don't use UDM on DRM-protected content: UDM does not and will not break copy protection.",
            "Many websites' terms forbid downloading, and it can be illegal in your country even for personal use.",
            "UDM comes with absolutely no warranty. The developers are not responsible for how you use it.",
        ).forEach { Text("•  $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 4.dp)) }
        Spacer(Modifier.height(6.dp))
        Row {
            listOf("Terms of use" to "TERMS.md", "Privacy" to "PRIVACY.md", "License" to "LICENSE").forEach { (t, f) ->
                Text(buildAnnotatedString { withStyle(SpanStyle(color = UdmBlue, fontWeight = FontWeight.SemiBold)) { append(t) } },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(end = 14.dp).clickable { uri.openUri(REPO_FILES + f) })
            }
        }
    }
}
