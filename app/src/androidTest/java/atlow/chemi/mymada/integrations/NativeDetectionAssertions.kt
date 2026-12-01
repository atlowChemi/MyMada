package atlow.chemi.mymada.integrations

import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import atlow.chemi.mymada.R
import atlow.chemi.mymada.recieversAndServices.ActionReceiver
import org.junit.Assert.*

/** Exercise the actual AppCompat menu, including its replacement on invalidation. */
internal fun <A : AppCompatActivity> assertNativeDetectionUpdates(scenario: ActivityScenario<A>) {
    fun checked(expected: Boolean) {
        onView(withId(R.id.toolbar)).check(matches(isDisplayed()))
        scenario.onActivity {
            val item = it.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.one)
            assertNotNull("Real toolbar must contain detection", item)
            assertEquals("Visible menu must follow persisted detection", expected, item.isChecked)
            assertEquals(Lifecycle.State.RESUMED, it.lifecycle.currentState)
        }
    }
    checked(true)
    scenario.onActivity {
        // Execute the notification Stop receiver without pausing or tapping this screen.
        ActionReceiver().onReceive(it, Intent().putExtra("action", "runInBG"))
        assertFalse(it.getSharedPreferences("Settings", 0).getBoolean("Mapp", true))
    }
    checked(false)
    scenario.onActivity { it.invalidateOptionsMenu() }
    checked(false)
    scenario.onActivity { it.getSharedPreferences("Settings", 0).edit().putBoolean("Mapp", true).apply() }
    checked(true)
    scenario.recreate()
    checked(true)
    scenario.onActivity { ActionReceiver().onReceive(it, Intent().putExtra("action", "runInBG")) }
    checked(false)
    scenario.moveToState(Lifecycle.State.CREATED)
    scenario.onActivity { it.getSharedPreferences("Settings", 0).edit().putBoolean("Mapp", true).commit() }
    scenario.moveToState(Lifecycle.State.RESUMED)
    checked(true)
    scenario.onActivity { ActionReceiver().onReceive(it, Intent().putExtra("action", "runInBG")) }
    checked(false)
}
