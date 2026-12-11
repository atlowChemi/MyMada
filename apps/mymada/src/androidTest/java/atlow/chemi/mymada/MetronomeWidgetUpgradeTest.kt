package atlow.chemi.mymada

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.recieversAndServices.MetroService
import atlow.chemi.mymada.recieversAndServices.MetroWidget
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run createFixture on the retained pre-controls APK, install -r, then verifyFixture. */
@RunWith(AndroidJUnit4::class)
class MetronomeWidgetUpgradeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = context.getSharedPreferences("widget-upgrade-test", 0)
    private val manager = AppWidgetManager.getInstance(context)
    private val host = AppWidgetHost(context, 2500)

    @Test fun createFixture() {
        val shell = instrumentation.uiAutomation.executeShellCommand("appwidget grantbind --package ${context.packageName}")
        shell.close()
        // Shell grant delivery is asynchronous; bind attempts are bounded below.
        val id = host.allocateAppWidgetId()
        val deadline = SystemClock.elapsedRealtime() + 5000
        var bound = false
        while (!bound && SystemClock.elapsedRealtime() < deadline) {
            bound = manager.bindAppWidgetIdIfAllowed(id, ComponentName(context, MetroWidget::class.java))
            if (!bound) Thread.sleep(50)
        }
        assertTrue("Widget host grant", bound)
        assertTrue(prefs.edit().putInt("id", id).commit())
        assertNotNull(manager.getAppWidgetInfo(id))
    }

    @Test fun verifyFixture() {
        val id = prefs.getInt("id", -1)
        assertTrue("Run createFixture before install -r", id > 0)
        val info = manager.getAppWidgetInfo(id)
        assertNotNull("Installed widget binding retained", info)
        ActivityScenario.launch(UtillitiesAndTools::class.java).use { screen ->
            lateinit var view: AppWidgetHostView
            try {
                screen.onActivity {
                    host.startListening()
                    // A launcher uses platform views. AppCompat's activity inflater substitutes
                    // AppCompatImageView, whose setImageResource is not RemoteViews-callable on API24.
                    view = host.createView(context.applicationContext, id, info)
                    it.findViewById<FrameLayout>(android.R.id.content).addView(view)
                    context.sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                        .setComponent(ComponentName(context, MetroWidget::class.java))
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(id)))
                }
                await {
                    var present = false
                    // Wait for the new provider update, not a placeholder or cached pre-upgrade PendingIntent.
                    instrumentation.runOnMainSync {
                        present = widgetButton(view, context.getString(R.string.startT)) != null
                    }
                    present
                }
                instrumentation.runOnMainSync { requireNotNull(widgetButton(view, context.getString(R.string.startT))).performClick() }
                await { MetroService.running }
                await {
                    var ready = false
                    instrumentation.runOnMainSync { ready = widgetButton(view, context.getString(R.string.MetroStop)) != null }
                    ready
                }
                instrumentation.runOnMainSync { requireNotNull(widgetButton(view, context.getString(R.string.MetroStop))).performClick() }
                await { !MetroService.running }
                // Also exercise an RN-installed PendingIntent's original action contract.
                context.sendBroadcast(Intent(context, MetroWidget::class.java).setAction("ON_CLICK_TAG"))
                await { MetroService.running }
                context.sendBroadcast(Intent(context, MetroWidget::class.java).setAction("ON_CLICK_TAG"))
                await { !MetroService.running }
            } finally {
                instrumentation.runOnMainSync { MetroService.stop(context); host.stopListening() }
            }
        }
    }

    private fun widgetButton(root: View, label: String): View? {
        if (root.contentDescription == label) {
            var action: View? = root
            while (action != null && !action.isClickable) action = action.parent as? View
            return action
        }
        if (root is android.view.ViewGroup) for (index in 0 until root.childCount) {
            widgetButton(root.getChildAt(index), label)?.let { return it }
        }
        return null
    }

    private fun await(condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 8000
        while (!condition() && SystemClock.elapsedRealtime() < end) Thread.sleep(25)
        assertTrue(condition())
    }
}
