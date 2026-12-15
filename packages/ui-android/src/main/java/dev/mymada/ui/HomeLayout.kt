package dev.mymada.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Apps own branding, toolbar actions, destinations and banner lifecycle. */
@Composable
fun HomeLayout(
    modifier: Modifier = Modifier,
    gridModifier: Modifier = Modifier,
    background: @Composable () -> Unit = {},
    topBar: @Composable () -> Unit = {},
    gridBackground: @Composable () -> Unit = {},
    banner: @Composable () -> Unit = {},
    content: LazyGridScope.() -> Unit,
) {
    Box(modifier.fillMaxSize()) {
        background()
        Scaffold(containerColor = Color.Transparent, topBar = topBar) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Box(Modifier.weight(1f)) {
                    gridBackground()
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = gridModifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        content = content,
                    )
                }
                banner()
            }
        }
    }
}

/** One accessible button; text wraps and grows with the user's font scale. */
@Composable
fun HomeTile(
    title: String,
    image: Painter,
    modifier: Modifier = Modifier,
    iconTint: Color = Color.Unspecified,
    containerColor: Color = Color.White,
    contentColor: Color = Color.Black,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Column(modifier.fillMaxWidth().shadow(5.dp, shape).clip(shape).background(containerColor)
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 150.dp).padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        Icon(image, contentDescription = null, modifier = Modifier.size(80.dp), tint = iconTint)
        Text(title, modifier = Modifier.fillMaxWidth(), color = contentColor,
            style = MaterialTheme.typography.headlineSmall, fontSize = 20.sp,
            lineHeight = 28.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
    }
}
