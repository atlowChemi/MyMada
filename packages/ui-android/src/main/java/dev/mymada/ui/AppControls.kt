package dev.mymada.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow

/** Keep detection in actions and playback above navigation, independent of scrolling content. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    search: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = search ?: { Text(title, style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = modifier,
        navigationIcon = { if (search == null) navigationIcon() },
        actions = { if (search == null) actions() },
    )
}

@Composable
fun AppBackButton(label: String, modifier: Modifier = Modifier, onBack: () -> Unit) {
    IconButton(onClick = onBack, modifier = modifier) {
        Icon(painterResource(R.drawable.ic_back), contentDescription = label, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun AppNavigationBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    persistentControls: @Composable () -> Unit = {},
    icon: @Composable (Int) -> Unit,
) {
    require(labels.size == 4 && selectedIndex in labels.indices)
    Column(modifier) {
        persistentControls()
        val colors = MaterialTheme.colorScheme
        val largeText = LocalDensity.current.fontScale > 1.3f
        val labelStyle = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp,
            fontSize = if (largeText) 11.sp else 12.sp,
            textGeometricTransform = if (largeText) TextGeometricTransform(scaleX = .82f) else null)
        HorizontalDivider(color = colors.outlineVariant)
        NavigationBar(containerColor = colors.surfaceVariant) {
            labels.forEachIndexed { index, label ->
                NavigationBarItem(
                    selected = index == selectedIndex,
                    onClick = { onSelect(index) },
                    icon = { icon(index) },
                    colors = NavigationBarItemDefaults.colors(
                        indicatorColor = LocalAppAccents.current.selected,
                        selectedIconColor = colors.onSurface, selectedTextColor = colors.onSurface,
                        unselectedIconColor = colors.onSurfaceVariant, unselectedTextColor = colors.onSurfaceVariant),
                    label = { Text(label, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                        style = labelStyle, fontWeight = if (index == selectedIndex) FontWeight.Bold else FontWeight.Medium) },
                )
            }
        }
    }
}

@Composable
fun Modifier.appHeroBackground(): Modifier {
    val accents = LocalAppAccents.current
    return drawBehind {
        drawRect(accents.action)
        val radius = size.width * .33f
        val x = radius - 25.dp.toPx()
        val center = Offset(if (layoutDirection == LayoutDirection.Rtl) x else size.width - x, size.height / 2)
        drawCircle(Color.White.copy(alpha = 8f / 255), radius + 34.dp.toPx(), center)
        drawCircle(Color.White.copy(alpha = 9f / 255), radius + 16.dp.toPx(), center)
        drawCircle(accents.highlight, radius, center)
    }
}

enum class BadgeTone { Neutral, Warning, Attention, Success }

@Composable
fun AppBadge(label: String, modifier: Modifier = Modifier, tone: BadgeTone = BadgeTone.Neutral) {
    val colors = MaterialTheme.colorScheme
    val accents = LocalAppAccents.current
    val (fill, ink) = when (tone) {
        BadgeTone.Neutral -> colors.surfaceVariant to colors.onSurfaceVariant
        BadgeTone.Warning -> colors.secondaryContainer to colors.onSecondaryContainer
        BadgeTone.Attention -> colors.primaryContainer to colors.onPrimaryContainer
        BadgeTone.Success -> accents.success to accents.onSuccess
    }
    Surface(modifier, shape = MaterialTheme.shapes.small, color = fill, contentColor = ink) {
        Text(label, Modifier.padding(horizontal = 9.dp, vertical = 4.dp), color = ink,
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun AppPrimaryButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    icon: Int? = null, colors: ButtonColors = ButtonDefaults.buttonColors(
        containerColor = LocalAppAccents.current.action, contentColor = Color.White)) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 54.dp),
        shape = MaterialTheme.shapes.medium,
        colors = colors) {
        if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
fun AppActionCard(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    enabled: Boolean = true,
) {
    Card(
        onClick = onClick,
        modifier = modifier.heightIn(min = AppSpacing.minimumTarget),
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(AppSpacing.large), verticalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            supportingText?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
fun AppTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            modifier = Modifier.clearAndSetSemantics {})
        OutlinedTextField(
            value = value, onValueChange = onValueChange, minLines = if (singleLine) 1 else 3,
            modifier = modifier.fillMaxWidth().semantics {
                contentDescription = label
                if (error != null) error(error)
            },
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surfaceContainer,
                focusedContainerColor = colors.surfaceContainer, unfocusedBorderColor = colors.outlineVariant),
            enabled = enabled, isError = error != null, singleLine = singleLine, shape = MaterialTheme.shapes.medium,
            keyboardOptions = keyboardOptions,
            textStyle = if (keyboardOptions.keyboardType == androidx.compose.ui.text.input.KeyboardType.Email)
                LocalTextStyle.current.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr)
            else LocalTextStyle.current,
            supportingText = error?.let { { Text(it) } },
        )
    }
}

@Composable
fun AppMenuRow(title: String, icon: Int, onClick: () -> Unit, modifier: Modifier = Modifier, subtitle: String? = null,
    enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainer, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Surface(color = colors.tertiaryContainer, shape = MaterialTheme.shapes.medium) {
                Icon(painterResource(icon), null, Modifier.padding(10.dp).size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
            }
            Icon(painterResource(R.drawable.home_next), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
fun AppFilters(scroll: androidx.compose.foundation.ScrollState = rememberScrollState(), content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, start = 12.dp, end = 12.dp, bottom = 4.dp)
        .horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

private val controlBold = FontFamily(Font(R.font.opensans_hebrew_bold, FontWeight.Bold))

@Composable
fun AppAppearanceSelector(value: AppAppearance, select: (AppAppearance) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.appearance), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        val colors = MaterialTheme.colorScheme
        Row(Modifier.fillMaxWidth().selectableGroup().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppAppearance.entries.forEach { option ->
                val active = option == value
                Surface(selected = active, onClick = { select(option) },
                    modifier = Modifier.weight(1f).fillMaxHeight().semantics { role = Role.RadioButton },
                    shape = MaterialTheme.shapes.medium,
                    border = if (active) BorderStroke(2.dp, colors.primary) else BorderStroke(1.dp, colors.outlineVariant),
                    color = if (active) colors.primaryContainer else colors.surfaceContainer,
                    contentColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant) {
                    Column(Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                        Icon(painterResource(option.icon), null, Modifier.size(24.dp))
                        Text(stringResource(option.label), style = MaterialTheme.typography.labelLarge,
                            fontFamily = controlBold, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
fun AppFilterChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    FilterChip(selected = selected, enabled = enabled, onClick = onClick,
        label = { Text(label, fontFamily = controlBold, fontWeight = FontWeight.Bold, fontSize = 15.sp) },
        shape = MaterialTheme.shapes.medium, border = null,
        colors = FilterChipDefaults.filterChipColors(containerColor = colors.surfaceVariant,
            labelColor = colors.onSurfaceVariant, selectedContainerColor = LocalAppAccents.current.action,
            selectedLabelColor = Color.White), modifier = modifier.heightIn(min = 48.dp))
}

@Composable
fun AppDirectoryCard(title: String, subtitle: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, timestamp: String? = null, avatarColor: Color = MaterialTheme.colorScheme.tertiaryContainer,
    icon: Int? = null,
    badges: @Composable FlowRowScope.() -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth(),
        color = colors.surfaceContainer, shape = RoundedCornerShape(20.dp), border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.padding(13.dp), horizontalArrangement = Arrangement.spacedBy(11.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val large = LocalDensity.current.fontScale > 1.3f
            if (!large && title.isNotEmpty()) {
                AppAvatar(title, icon, avatarColor)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(title, Modifier.padding(end = 6.dp), style = type.titleMedium, fontWeight = FontWeight.Bold)
                    timestamp?.let { Text(it, style = type.labelSmall, color = colors.onSurfaceVariant) }
                }
                Text(subtitle, color = colors.onSurfaceVariant, style = type.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp), content = badges)
            }
            if (!large) Icon(painterResource(R.drawable.home_next), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
fun AppAvatar(name: String, icon: Int? = null, color: Color = MaterialTheme.colorScheme.tertiaryContainer) {
    Surface(Modifier.size(42.dp).clearAndSetSemantics {}, shape = MaterialTheme.shapes.medium, color = color) {
        Box(contentAlignment = Alignment.Center) {
            if (icon != null) Icon(painterResource(icon), null, Modifier.size(22.dp))
            else if (name.isNotBlank()) Text(name.substring(0, name.offsetByCodePoints(0, 1)),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
fun AppConfirmation(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmModifier: Modifier = Modifier,
    dismissModifier: Modifier = Modifier,
) {
    Dialog(onDismissRequest = onDismiss) {
        val colors = MaterialTheme.colorScheme
        Surface(color = colors.surfaceContainer, shape = MaterialTheme.shapes.large) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() })
                Text(message, color = colors.onSurfaceVariant)
                AppPrimaryButton(confirmLabel, onConfirm, confirmModifier)
                TextButton(onClick = onDismiss, modifier = dismissModifier.fillMaxWidth()) {
                    Text(dismissLabel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun AppStatus(message: String, modifier: Modifier = Modifier, isError: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = if (isError) colors.errorContainer else colors.primaryContainer,
    ) {
        Text(message, Modifier.padding(AppSpacing.medium).semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** The host owns rows, filters and errors. A null callback disables both refresh paths. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRefreshList(
    refreshing: Boolean,
    refreshLabel: String,
    onRefresh: (() -> Unit)?,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    listModifier: Modifier = Modifier,
    errorMessage: String? = null,
    reverseLayout: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(AppSpacing.large),
    spacing: androidx.compose.ui.unit.Dp = AppSpacing.small,
    header: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val refresh = rememberUpdatedState(onRefresh?.takeUnless { refreshing })
    val pull = rememberPullToRefreshState()
    var requested by remember(state) { mutableStateOf(false) }
    var result by remember(state) { mutableStateOf<String?>(null) }
    val complete = stringResource(R.string.update_complete)
    fun request(): Boolean {
        val action = refresh.value ?: return false
        if (requested) return false
        requested = true
        result = null
        action()
        return true
    }
    LaunchedEffect(requested, refreshing) {
        if (requested && !refreshing) {
            result = errorMessage ?: complete
            requested = false
        }
    }
    LaunchedEffect(result) {
        if (result != null) {
            kotlinx.coroutines.delay(1800)
            result = null
        }
    }
    Column(modifier.pullToRefresh(
        isRefreshing = requested && refreshing, state = pull, enabled = refresh.value != null,
        onRefresh = { request() },
    )) {
        val fraction = pull.distanceFraction
        val status = when {
            requested -> stringResource(R.string.update_running)
            result != null -> result
            fraction >= 1f -> stringResource(R.string.update_release)
            fraction > 0f -> stringResource(R.string.update_pull)
            else -> null
        }
        if (status != null) Row(Modifier.fillMaxWidth()
            .then(if (requested || result != null) Modifier.heightIn(min = 64.dp)
                else Modifier.height(64.dp * fraction.coerceAtMost(1f)))
            .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            if (!requested && result == null) Icon(painterResource(R.drawable.ic_back), null,
                Modifier.size(22.dp).rotate(if (LocalLayoutDirection.current == LayoutDirection.Rtl) 90f else -90f),
                tint = MaterialTheme.colorScheme.primary)
            Text(status, color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleSmall, fontFamily = controlBold,
                fontWeight = FontWeight.Bold, fontSize = 15.sp, textAlign = TextAlign.Center)
        }
        header()
        LazyColumn(
            state = state,
            modifier = listModifier.fillMaxSize().semantics {
                if (refresh.value != null) customActions = listOf(CustomAccessibilityAction(refreshLabel, ::request))
            },
            reverseLayout = reverseLayout,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content,
        )
    }
}

@Composable
fun AppEmptyState(icon: Int, title: String, subtitle: String) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(color = colors.primaryContainer, shape = MaterialTheme.shapes.large) {
            Icon(painterResource(icon), null, Modifier.padding(18.dp).size(32.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center)
        Text(subtitle, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
