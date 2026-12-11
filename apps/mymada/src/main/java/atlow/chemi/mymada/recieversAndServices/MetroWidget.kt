package atlow.chemi.mymada.recieversAndServices

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.core.app.PendingIntentCompat
import atlow.chemi.mymada.R
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.background
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.action.actionSendBroadcast
import androidx.glance.layout.Box
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.compose.ui.unit.dp

class MetroWidget : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MetronomeHomeWidget()
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        // Existing RN widget RemoteViews can retain this PendingIntent until their next update.
        if (intent.action == "ON_CLICK_TAG") {
            ActionReceiver().onReceive(context,
                Intent(context, ActionReceiver::class.java).putExtra("action", "widget"))
        }
    }
    companion object {
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, MetroWidget::class.java))
            if (ids.isNotEmpty()) context.sendBroadcast(Intent(context, MetroWidget::class.java)
                .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
        }
    }
}

class MetronomeHomeWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val description = context.getString(if (MetroService.running) R.string.MetroStop else R.string.startT)
            Box(GlanceModifier.size(70.dp).background(ImageProvider(R.drawable.metro_widget))
                .clickable(actionSendBroadcast(Intent(context, ActionReceiver::class.java).putExtra("action", "widget"))))
            {
                Image(ImageProvider(R.drawable.ic_metronome_tile_white), description,
                    GlanceModifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 10.dp))
            }
        }
    }
}
