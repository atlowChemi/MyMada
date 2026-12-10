package atlow.chemi.mymada.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import atlow.chemi.mymada.R
import atlow.chemi.mymada.oxygen.OxygenScreen

class OxyCalc : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        fragmentContent(R.id.oxygen_compose) { OxygenScreen() }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(R.string.button_g)
    }
}
