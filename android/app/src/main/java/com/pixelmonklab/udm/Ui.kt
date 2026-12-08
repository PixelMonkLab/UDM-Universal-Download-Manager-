package com.pixelmonklab.udm

import androidx.compose.foundation.isSystemInDarkTheme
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
