package atlow.chemi.mymada.integrations

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import atlow.chemi.mymada.R

@Composable
internal fun VolunteerScreen(officialApp: () -> Unit, enterCode: () -> Unit, requestCode: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { android.view.View(it).apply { setBackgroundResource(R.drawable.ic_bgg) } },
            modifier = Modifier.fillMaxSize())
        AndroidView(factory = { android.view.View(it).apply { setBackgroundResource(R.drawable.curve_toolbar_bg) } },
            modifier = Modifier.fillMaxWidth().height(130.dp))
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 22.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Box(Modifier.matchParentSize().padding(horizontal = 5.dp).padding(bottom = 10.dp)
                    .background(colorResource(R.color.White), RoundedCornerShape(40.dp)).testTag("volunteer-panel"))
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(13.dp)) {
                    Text(stringResource(R.string.notMada), color = colorResource(R.color.ColorRedDark),
                        fontSize = 21.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.notM), fontSize = 25.sp, textAlign = TextAlign.Center,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp))
                }
            }
            val colors = ButtonDefaults.buttonColors(containerColor = colorResource(R.color.ColorNice))
            Button(officialApp, Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag("volunteer-official"), colors = colors) {
                Text(stringResource(R.string.title_mda), fontSize = 20.sp, textAlign = TextAlign.Center)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enterCode, Modifier.weight(1f).heightIn(min = 85.dp).testTag("volunteer-code"), colors = colors) {
                    Text(stringResource(R.string.title_code), fontSize = 20.sp, textAlign = TextAlign.Center)
                }
                Button(requestCode, Modifier.weight(1f).heightIn(min = 85.dp).testTag("volunteer-request"), colors = colors) {
                    Text(stringResource(R.string.title_activity_code), fontSize = 20.sp, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
