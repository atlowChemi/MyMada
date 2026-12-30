package dev.mymada.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun AppHomeHero(title: String, icon: Int, onClick: () -> Unit, modifier: Modifier = Modifier,
    subtitle: String? = null) {
    val accents = LocalAppAccents.current
    Surface(onClick = onClick, modifier = modifier, color = accents.action,
        contentColor = Color.White, shape = MaterialTheme.shapes.extraLarge) {
        Row(Modifier.fillMaxWidth().heightIn(min = 132.dp).appHeroBackground()
            .padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                subtitle?.let { Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
            }
            Surface(color = accents.heroIcon, contentColor = accents.onHeroIcon, shape = CircleShape) {
                Icon(painterResource(icon), null, Modifier.padding(18.dp).size(36.dp))
            }
        }
    }
}

@Composable
fun AppHomeSection(title: String, gap: androidx.compose.ui.unit.Dp = AppSpacing.medium,
    content: @Composable RowScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(gap), content = content)
    }
}

enum class TilePosition { Single, Start, Middle, End }

@Composable
fun RowScope.AppHomeTile(title: String, icon: Int, container: Color, onClick: () -> Unit,
    modifier: Modifier = Modifier, subtitle: String? = null, position: TilePosition = TilePosition.Single) {
    val shape = when (position) {
        TilePosition.Single -> MaterialTheme.shapes.large
        TilePosition.Start -> RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp)
        TilePosition.Middle -> androidx.compose.ui.graphics.RectangleShape
        TilePosition.End -> RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp)
    }
    Surface(onClick = onClick, shape = shape, color = container, modifier = modifier.weight(1f).fillMaxHeight()) {
        Column(Modifier.heightIn(min = if (subtitle == null) 68.dp else 78.dp).padding(10.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (LocalDensity.current.fontScale <= 1.3f) Icon(painterResource(icon), null, Modifier.size(21.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
            }
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center) }
        }
    }
}

@Composable
fun AppSimulationButton(title: String, subtitle: String, icon: Int, onClick: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val tint = if (enabled) colors.primary else colors.onSurface.copy(alpha = .38f)
    Surface(onClick = onClick, enabled = enabled, modifier = modifier, color = colors.surfaceContainer,
        shape = MaterialTheme.shapes.large, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Icon(painterResource(icon), null, Modifier.size(24.dp).testTag("simulator-icon"), tint = tint)
            FlowRow(Modifier.weight(1f).testTag("simulator-label"), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, Modifier.alignByBaseline(), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, color = tint)
                Text(subtitle, Modifier.alignByBaseline(), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.home_next), null, Modifier.size(18.dp), tint = tint)
        }
    }
}
