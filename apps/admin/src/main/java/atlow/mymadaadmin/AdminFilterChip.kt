package atlow.mymadaadmin

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun AdminFilterChip(label: Int, selected: Boolean, enabled: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    FilterChip(selected, onClick, modifier = modifier, enabled = enabled,
        label = { Text(stringResource(label)) },
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outline),
        colors = FilterChipDefaults.filterChipColors(
            labelColor = colors.onSurfaceVariant,
            selectedContainerColor = colors.primary.copy(alpha = 0.09f),
            selectedLabelColor = colors.primary))
}
