package dev.mymada.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ChatMessage(sender: String, text: String, status: String, color: Color, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), color = color) {
        Column(Modifier.padding(10.dp)) {
            Text(sender, fontFamily = AppFont, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(text, fontFamily = AppFont, fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
            Text(status, fontFamily = AppFont, fontSize = 12.sp)
        }
    }
}
