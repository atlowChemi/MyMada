package atlow.chemi.mymada.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import atlow.chemi.mymada.integrations.IntegrationTheme
import androidx.fragment.app.Fragment
import atlow.chemi.mymada.R
import atlow.chemi.mymada.SettingsPage
import atlow.chemi.mymada.integrations.CustomDispatchScreen
import atlow.chemi.mymada.integrations.DispatchConfirmation
import atlow.chemi.mymada.integrations.dispatchProgress

class MainActivity3 : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        fragmentContent(R.id.main3) {
            IntegrationTheme { CustomDispatchScreen(::dispatchProgress) { DispatchConfirmation.show(this@MainActivity3, it) } }
        }
}
