package atlow.chemi.mymada.settings

import android.content.SharedPreferences
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import atlow.chemi.mymada.LocalizedComposeTestActivity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DetectionStateEffectTest {
    @get:Rule val compose = createAndroidComposeRule<LocalizedComposeTestActivity>()

    @Test fun pauseDisposalAndCallbackReplacementDoNotLeakObservers() {
        val stored = compose.activity.getSharedPreferences("detection-effect-test", 0)
        stored.edit().clear().commit()
        val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
        val preferences = object : SharedPreferences by stored {
            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
                assertTrue("Duplicate registration", listeners.add(listener))
                stored.registerOnSharedPreferenceChangeListener(listener)
            }
            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
                assertTrue("Unregister without registration", listeners.remove(listener))
                stored.unregisterOnSharedPreferenceChangeListener(listener)
            }
        }
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        val visible = mutableStateOf(true)
        val first = mutableListOf<Boolean>()
        val second = mutableListOf<Boolean>()
        val callback = mutableStateOf<(Boolean) -> Unit>({ first.add(it) })
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                if (visible.value) DetectionStateEffect(preferences, onChange = callback.value)
            }
        }
        compose.runOnIdle {
            assertEquals(listOf(false), first)
            assertEquals(1, listeners.size)
            stored.edit().putBoolean("Mapp", true).commit()
        }
        compose.runOnIdle {
            assertEquals(listOf(false, true), first)
            owner.registry.currentState = Lifecycle.State.CREATED
            assertTrue("Paused observer retained", listeners.isEmpty())
            stored.edit().putBoolean("Mapp", false).commit()
        }
        compose.runOnIdle {
            assertEquals("Paused callback fired", listOf(false, true), first)
            callback.value = { second.add(it) }
        }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.runOnIdle {
            assertEquals("Resume must refresh with current callback", listOf(false), second)
            assertEquals(1, listeners.size)
            stored.edit().putBoolean("Mapp", true).commit()
        }
        compose.runOnIdle {
            assertEquals(listOf(false, true), second)
            visible.value = false
        }
        compose.runOnIdle {
            assertTrue("Disposed observer retained", listeners.isEmpty())
            stored.edit().putBoolean("Mapp", false).commit()
        }
        compose.runOnIdle {
            assertEquals("Disposed callback fired", listOf(false, true), second)
            owner.registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
