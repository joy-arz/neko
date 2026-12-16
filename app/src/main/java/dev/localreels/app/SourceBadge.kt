package dev.localreels.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.localreels.source.Site

private val accents = listOf(
    Color(0xFF8BCAFE), Color(0xFFFFB778), Color(0xFF6EE7CF), Color(0xFFECA5FF),
    Color(0xFFFF9EAD), Color(0xFFACB7FF), Color(0xFFB7E682), Color(0xFFFFD67E)
)

internal val Site.badgeLetters: String
    get() = when (this) {
        Site.RULE34 -> "34"
        Site.REDGIFS -> "RG"
        Site.EROME -> "EM"
        Site.MISSAV -> "M"
        Site.FAPCAT -> "FC"
        Site.PORNHUB -> "PH"
        Site.KINGBOKEP -> "KB"
        Site.KANTOTPLUS -> "KP"
        else -> label.filter(Char::isUpperCase).takeIf { it.length >= 2 }?.take(2)
            ?: label.take(2).uppercase()
    }

// A decorative local mark. The adjacent source name scales with text size and labels the control.
@Composable
internal fun SourceBadge(site: Site, size: Dp = 26.dp, selected: Boolean = false) {
    val tint = when (site) {
        Site.MISSAV -> Color(0xFFFF9DBE)
        Site.FAPCAT -> Color(0xFF87DCFF)
        Site.RULE34 -> Color(0xFFACDF79)
        Site.PORNHUB -> orange
        Site.REDGIFS -> Color(0xFFFF8698)
        Site.EROME -> Color(0xFFC4ABFF)
        else -> accents[(site.name.hashCode() and Int.MAX_VALUE) % accents.size]
    }
    val letters = site.badgeLetters
    val font = with(LocalDensity.current) { (size * if (letters.length == 1) .53f else .405f).toSp() }
    Box(Modifier.size(size).clearAndSetSemantics { }
        .background(ink, CircleShape)
        .border(1.dp, if (selected) orange else tint.copy(alpha = .83f), CircleShape)
        .padding(2.dp)
        .background(Brush.verticalGradient(listOf(tint.copy(alpha = .28f), tint.copy(alpha = .07f))), CircleShape),
        contentAlignment = Alignment.Center) {
        Text(letters, color = tint, maxLines = 1,
            style = TextStyle(fontWeight = FontWeight.Black, fontSize = font, lineHeight = font))
    }
}
