package atlow.chemi.mymada.home

import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import atlow.chemi.mymada.R
import atlow.chemi.mymada.ui.*
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Framework-restored arguments keep the native prompt and its destination across recreation. */
class HomePrompt : DialogFragment() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isCancelable = false
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        return composeDialog {
            AppDialogContent(args.getInt("title").takeIf { it != 0 }?.let(::getString), buttons = {
                AppDialogButton(R.string.dialog_no, "dialog-negative") { dismiss() }
                AppDialogButton(args.getInt("positive"), "dialog-positive") {
                val intent = requireNotNull(BundleCompat.getParcelable(args, "intent", Intent::class.java))
                if (args.getBoolean("forResult")) {
                    // Keep the installed Home activity's overlay return contract during migration.
                    requireActivity().startActivityForResult(intent, args.getInt("request"))
                } else startActivity(intent)
                dismiss()
                }
            }) { Text(getString(args.getInt("message")), Modifier.padding(horizontal = 24.dp)) }
        }
    }

    companion object {
        @JvmStatic fun show(activity: FragmentActivity, message: Int, title: Int, positive: Int,
                            intent: Intent, forResult: Boolean, request: Int) {
            HomePrompt().apply {
                arguments = Bundle().apply {
                    putInt("message", message)
                    putInt("title", title)
                    putInt("positive", positive)
                    putParcelable("intent", intent)
                    putBoolean("forResult", forResult)
                    putInt("request", request)
                }
            }.show(activity.supportFragmentManager, "home-prompt")
        }
    }
}
