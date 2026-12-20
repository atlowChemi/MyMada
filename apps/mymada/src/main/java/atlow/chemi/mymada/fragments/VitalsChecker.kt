package atlow.chemi.mymada.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.*
import androidx.fragment.app.Fragment
import atlow.chemi.mymada.R
import atlow.chemi.mymada.tools.vitals.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VitalsChecker : Fragment() {
    override fun onResume() {
        super.onResume()
        // The host resets its title after restoring Fragments in super.onCreate().
        requireActivity().setTitle(R.string.button_e)
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        fragmentContent(R.id.vitalsResult) {
            val ranges by produceState(nativeVitals) {
                val store = VitalsStore(requireContext().filesDir)
                value = withContext(Dispatchers.IO) { store.cached() }
                value = withContext(Dispatchers.IO) { store.refresh() }
            }
            VitalsScreen(ranges)
        }
}
