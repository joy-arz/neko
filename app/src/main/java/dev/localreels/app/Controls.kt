package dev.localreels.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun Tool(icon: ImageVector, label: String, action: () -> Unit) {
    IconButton(onClick = action) {
        Box(Modifier.size(40.dp).background(Color(0xFF302633), RoundedCornerShape(15.dp))
            .border(1.dp, Color.White.copy(alpha = .09f), RoundedCornerShape(15.dp)),
            contentAlignment = Alignment.Center) { Icon(icon, label, tint = Color(0xFFFFB49F)) }
    }
}

@Composable
internal fun ModeBar(web: Boolean, switch: () -> Unit, library: () -> Unit, sources: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        IconButton(onClick = library) {
            Box(Modifier.size(40.dp).background(Color(0xEA261F2B), CircleShape)
                .border(1.dp, Color.White.copy(.16f), CircleShape), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(19.dp).semantics { contentDescription = "Library" }) {
                    val edge = size.width * .43f
                    for (x in 0..1) for (y in 0..1) drawRoundRect(Color.White,
                        Offset(x * (size.width-edge), y * (size.height-edge)), Size(edge, edge),
                        androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
                }
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Row(Modifier.widthIn(max = 226.dp).shadow(6.dp, CircleShape)
                .background(Color(0xF0251E2A), CircleShape).border(1.dp, Color.White.copy(.19f), CircleShape)
                .padding(horizontal = 4.dp).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
                listOf("Feed", "Browse").forEachIndexed { i, label ->
                    val active = web == (i == 1)
                    val tone = if (active) Color(0xFF231721) else Color(0xFFF6EAF2)
                    Row(Modifier.weight(1f).height(48.dp).clip(CircleShape)
                        .selectable(active, role = Role.Tab) { if (!active) switch() }
                        .padding(vertical = 4.dp).fillMaxHeight()
                        .then(if (active) Modifier.background(Brush.horizontalGradient(
                            listOf(Color(0xFFFFB39D), Color(0xFFFF8B78))), CircleShape) else Modifier),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        Icon(if (i == 0) Icons.Rounded.PlayArrow else Icons.Rounded.Search, null,
                            Modifier.size(17.dp), tint = tone)
                        Spacer(Modifier.width(3.dp))
                        Text(label, color = tone, style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
        if (sources != null) Tool(Icons.Rounded.Settings, "Sources", sources)
        else Image(painterResource(R.drawable.neko), null, Modifier.size(48.dp).padding(9.dp))
    }
}

@Composable
internal fun Section(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(Brush.linearGradient(
        listOf(Color(0xFF382A3C), Color(0xFF241F2D))), RoundedCornerShape(24.dp))
        .border(1.dp, Color.White.copy(alpha = .08f), RoundedCornerShape(24.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun Choice(label: String, active: Boolean, action: () -> Unit) {
    FilterChip(selected = active, onClick = action, shape = CircleShape,
        leadingIcon = if (active) ({ Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }) else null,
        label = { Text(label, maxLines = 1) },
        colors = FilterChipDefaults.filterChipColors(containerColor = Color(0xFF27212D),
            selectedContainerColor = Color(0xFF553239), selectedLabelColor = Color(0xFFFFBAA9),
            selectedLeadingIconColor = Color(0xFFFFBAA9)),
        border = BorderStroke(1.dp, if (active) Color(0xFFBB7066) else Color(0xFF493C50)))
}
