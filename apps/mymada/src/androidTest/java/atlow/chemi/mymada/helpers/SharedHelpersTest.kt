package atlow.chemi.mymada.helpers

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Color
import android.util.AttributeSet
import android.view.LayoutInflater
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.R
import atlow.chemi.mymada.classes.AnimatedColor
import atlow.chemi.mymada.settings.matchSettingsSpacing
import atlow.chemi.mymada.ui.matchPublishedSpacing
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Modifier

class SharedHelpersTest {
    @Test fun checkedPreferenceWritesPropagateCommitFailureAndSkipUnchangedMigrations() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val real = target.getSharedPreferences("shared-helpers-commit-test", 0)
        var commits = 0
        val prefs = object : SharedPreferences by real {
            override fun edit() = object : SharedPreferences.Editor by real.edit() {
                override fun apply() = error("Expected synchronous commit")
                override fun commit(): Boolean { commits++; return false }
            }
        }
        real.edit().clear().putString("sleep", "2").commit()
        try {
            assertFalse(atlow.chemi.mymada.settings.PreferenceMigration.migrateFile(prefs, "Settings"))
            assertEquals(1, commits)
            real.edit().putInt("sleep", 2).commit()
            assertTrue(atlow.chemi.mymada.settings.PreferenceMigration.migrateFile(prefs, "Settings"))
            assertEquals(1, commits)
        } finally { real.edit().clear().commit() }
    }

    @Test fun spacingPoliciesRetainWrappingRtlAndUnboundedWidthDifferences() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val label = android.widget.TextView(instrumentation.targetContext).apply {
                text = "123"
                textSize = 18f
                layoutDirection = android.view.View.LAYOUT_DIRECTION_LTR
            }
            val unbounded = android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
            val wide = android.view.View.MeasureSpec.makeMeasureSpec(1000, android.view.View.MeasureSpec.AT_MOST)
            label.matchPublishedSpacing(wide)
            label.matchSettingsSpacing(wide)
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                label.matchPublishedSpacing(wide)
                assertFalse(label.isFallbackLineSpacing)
                label.matchPublishedSpacing(unbounded)
                assertTrue(label.isFallbackLineSpacing)
                label.matchSettingsSpacing(unbounded)
                // Settings only override the platform default from API33 onward.
                assertEquals(android.os.Build.VERSION.SDK_INT < 33, label.isFallbackLineSpacing)
                label.layoutDirection = android.view.View.LAYOUT_DIRECTION_RTL
                label.matchPublishedSpacing(wide)
                assertTrue("Neutral numbers follow the RTL layout", label.isFallbackLineSpacing)
                label.layoutDirection = android.view.View.LAYOUT_DIRECTION_LTR
                label.setPadding(500, 0, 500, 0)
                label.matchPublishedSpacing(wide)
                assertTrue("Compound padding reduces the available width", label.isFallbackLineSpacing)
                label.setPadding(0, 0, 0, 0)
                for (text in listOf("First\nSecond", "שלום")) {
                    label.text = text
                    label.matchPublishedSpacing(wide)
                    assertTrue(text, label.isFallbackLineSpacing)
                    label.matchSettingsSpacing(wide)
                    assertTrue(text, label.isFallbackLineSpacing)
                }
            }
        }
    }

    @Test fun ratingLaunchCounterRetainsStoredKeysAndOptOutShortCircuit() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = target.getSharedPreferences("shared-helpers-rating-test", 0)
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                assertEquals("rate_app", name)
                return prefs
            }
        }
        prefs.edit().clear().commit()
        try {
            val before = System.currentTimeMillis()
            rateUs.app_launched(context)
            val first = prefs.getLong("date_first_launch", 0)
            assertTrue(first in before..System.currentTimeMillis())
            assertEquals(1L, prefs.getLong("launch_count", 0))
            rateUs.app_launched(context)
            assertEquals(first, prefs.getLong("date_first_launch", 0))
            assertEquals(2L, prefs.getLong("launch_count", 0))
            prefs.edit().putBoolean("dontshowagain", true).commit()
            rateUs.app_launched(context)
            assertEquals(2L, prefs.getLong("launch_count", 0))
        } finally { prefs.edit().clear().commit() }
    }

    @Test fun xmlInputConstructorsAndStaticBridgesRetainBehavior() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
            val type = FixedTextInputEditText::class.java
            type.getConstructor(Context::class.java).newInstance(context)
            type.getConstructor(Context::class.java, AttributeSet::class.java).newInstance(context, null)
            type.getConstructor(Context::class.java, AttributeSet::class.java, Int::class.javaPrimitiveType)
                .newInstance(context, null, 0)
            val input = atlow.chemi.mymada.dictionary.dictionaryFields(context)
            assertTrue(input.findViewById<android.view.View>(R.id.wordName) is FixedTextInputEditText)
            val color = UtilsJava::class.java.getMethod("getColorWrapper", Context::class.java, Int::class.javaPrimitiveType)
            assertTrue(Modifier.isStatic(color.modifiers))
            assertEquals(context.getColor(android.R.color.black), color.invoke(null, context, android.R.color.black))
            assertNotNull(UtilsJava.getDrawable(context, R.drawable.round_button))
            val drawable = UtilsJava::class.java.getMethod("getDrawable", Context::class.java, Int::class.javaPrimitiveType)
            assertTrue(Modifier.isStatic(drawable.modifiers))
            assertNotNull(drawable.invoke(null, context, R.drawable.round_button))
            assertTrue(Modifier.isStatic(rateUs::class.java.getMethod("app_launched", Context::class.java).modifiers))
        }
    }

    @Test fun hsvInterpolationKeepsEndpointAlphaAndInteriorArithmetic() {
        val start = 0x40ff0000
        val end = 0x8000ff00.toInt()
        val transition = AnimatedColor(start, end)
        assertEquals(start, transition.with(-1f))
        assertEquals(start, transition.with(0f))
        assertEquals(end, transition.with(1f))
        assertEquals(end, transition.with(2f))
        assertEquals(Color.YELLOW, transition.with(.5f))
        assertEquals(Color.HSVToColor(floatArrayOf(30f, 1f, 1f)), transition.with(.25f))
    }
}
