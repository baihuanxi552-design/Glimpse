package io.glimpse.app.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

enum class BadgeTone {
    PRIMARY,
    WARNING,
    ACCENT_GREEN,
    NEUTRAL
}

@Composable
fun MediaBadge(
    text: String,
    tone: BadgeTone = BadgeTone.NEUTRAL,
    modifier: Modifier = Modifier
) {
    val (bgColor, textColor) = when (tone) {
        BadgeTone.PRIMARY -> MiuixTheme.colorScheme.primary.copy(alpha = 0.14f) to MiuixTheme.colorScheme.primary
        BadgeTone.WARNING -> Color(0xFFFF7A00).copy(alpha = 0.16f) to Color(0xFFD95B00)
        BadgeTone.ACCENT_GREEN -> Color(0xFF16A34A).copy(alpha = 0.15f) to Color(0xFF15803D)
        BadgeTone.NEUTRAL -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f) to MiuixTheme.colorScheme.onSurface
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = textColor
        )
    }
}

fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes <= 0L) return "未知大小"
    return when {
        bytes >= 1024L * 1024L * 1024L -> {
            val gb = (bytes.toDouble() / (1024.0 * 1024.0 * 1024.0) * 100).roundToInt() / 100.0
            "$gb GB"
        }
        bytes >= 1024L * 1024L -> {
            val mb = (bytes.toDouble() / (1024.0 * 1024.0) * 10).roundToInt() / 10.0
            "$mb MB"
        }
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }
}
