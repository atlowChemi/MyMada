package dev.mymada.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class PickerCode(val name: String, val id: String, val category: String)

/** Hosts own the selection policy and the native/Compose search field. */
@Composable
fun ColumnScope.CodePicker(
    codes: List<PickerCode>, query: String, checked: (PickerCode) -> Boolean,
    toggle: (PickerCode) -> Unit, singleSelect: Boolean = false, search: @Composable (Modifier) -> Unit,
) {
    search(Modifier.fillMaxWidth().padding(horizontal = 4.dp).testTag("medical-query"))
    val visible = remember(codes, query) {
        codes.indices.filter { index ->
            val code = codes[index]
            query.isEmpty() || code.name.contains(query, true) || code.id.contains(query, true) ||
                (query.contains("לבבי") && code.category == "vasc")
        }
    }
    val style = TextStyle(fontFamily = AppFont, fontSize = 14.sp, lineHeight = 18.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = true))
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        LazyColumn(Modifier.weight(1f).testTag("medical-catalog")
            .then(if (singleSelect) Modifier.selectableGroup() else Modifier)) {
            // Catalog positions stay unique even for repeated separators and dispatch numbers.
            items(visible, key = { it }) { index ->
                val code = codes[index]
                val color = Color(when (code.category) {
                    "area", "pain" -> 0xff4bacc6
                    "trauma" -> 0xff8064a2
                    "vasc" -> 0xffc0504d
                    "resp" -> 0xff4f81bd
                    "neuro" -> 0xffa1a30e
                    "gastro" -> 0xffd8863a
                    "infect" -> 0xff829ca3
                    "pshyc" -> 0xff00b050
                    "ando" -> 0xff92d050
                    "pish" -> 0xffba8280
                    else -> 0xff6b7177
                })
                if (code.id == "sep") Surface(color = color) {
                    Text(code.name, style = style, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 17.dp))
                } else Row(Modifier.fillMaxWidth().testTag("medical-code-${code.id}")
                    .then(if (singleSelect) Modifier.heightIn(min = 48.dp)
                        .selectable(checked(code), role = Role.RadioButton) { toggle(code) }
                    else Modifier.toggleable(checked(code), role = Role.Checkbox) { toggle(code) })
                    .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (singleSelect) RadioButton(checked(code), onClick = null, modifier = Modifier.padding(horizontal = 10.dp))
                    else Checkbox(checked(code), onCheckedChange = null,
                        modifier = Modifier.padding(horizontal = 6.dp).size(18.dp),
                        colors = CheckboxDefaults.colors(checkedColor = color, uncheckedColor = color))
                    Text(code.name, style = style)
                }
                HorizontalDivider(color = Color(0xffd0d0d0))
            }
        }
    }
}
