package atlow.chemi.mymada.tools

import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.AppCompatSpinner
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import atlow.chemi.mymada.R

@Composable
internal fun ScoreChoice(choiceTag: String, theme: Int, title: String, options: Array<String>,
    selected: Int, onSelect: (Int) -> Unit) {
    val selection by rememberUpdatedState(onSelect)
    AndroidView(factory = { context ->
        AppCompatSpinner(ContextThemeWrapper(context, theme), null,
            androidx.appcompat.R.attr.spinnerStyle, Spinner.MODE_DROPDOWN).apply {
            tag = choiceTag
            contentDescription = title
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, options).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(selected)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = selection(position)
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
    }, update = { if (it.selectedItemPosition != selected) it.setSelection(selected) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag(choiceTag))
}

/** Decoration only; each score screen retains its text metrics and scrolling. */
@Composable
internal fun ScoreInfoCard(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(15.dp))
        .padding(start = 7.dp, end = 14.dp, top = 14.dp, bottom = 14.dp).height(IntrinsicSize.Min)) {
        Image(painterResource(R.drawable.ic_info), contentDescription = null,
            colorFilter = ColorFilter.tint(Color.Black),
            modifier = Modifier.padding(horizontal = 2.dp).size(24.dp))
        Box(Modifier.width(1.dp).fillMaxHeight().background(Color.Black))
        Spacer(Modifier.width(10.dp))
        content()
    }
}
