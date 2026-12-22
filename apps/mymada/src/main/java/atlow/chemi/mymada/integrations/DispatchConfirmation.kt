package atlow.chemi.mymada.integrations

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import atlow.chemi.mymada.R
import atlow.chemi.mymada.fragments.fragmentContent
import atlow.chemi.mymada.ui.AppDialogContent

internal enum class DispatchStage { FIRST_EDIT, INVALID_SUBMISSION, CONFIGURATION_UNAVAILABLE, PREVIEW_REACHED }

/** Each pager fragment owns one retained draft, including after cancelling a preview. */
internal class DispatchProgress(private val state: SavedStateHandle) : ViewModel() {
    fun first(stage: DispatchStage): Boolean {
        if (state.contains(stage.name)) return false
        state[stage.name] = true
        return true
    }
}

internal fun Fragment.dispatchProgress(stage: DispatchStage) {
    val type = dispatchType() ?: return
    if (!ViewModelProvider(this)[DispatchProgress::class.java].first(stage)) return
    SdkAnalytics.event(requireContext(), "dispatch_draft_progress", Bundle().apply {
        putString("dispatch_type", type.name.lowercase())
        putString("result", stage.name.lowercase())
    })
}

/** Snapshot the approved recipient/body across rotation; only opens the user's SMS composer. */
class DispatchConfirmation : DialogFragment() {
    internal var launchComposer: (Intent) -> Unit = { startActivity(it) }
    private var decided = false

    private fun decide(action: () -> DispatchResult) {
        if (decided) return
        decided = true
        val result = action()
        val source = requireArguments().getString("dispatch_type")
        DispatchType.entries.firstOrNull { it.name == source }?.let {
            SdkAnalytics.dispatchHandoff(requireContext(), it, result)
        }
        dismiss()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isCancelable = false
        setStyle(STYLE_NORMAL, R.style.AlertDialogStyle)
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val body = requireArguments().getString("body").orEmpty()
        val region = DispatchContract.region(requireArguments().getInt("region"))
        val phone = requireArguments().getString("phone") ?: DispatchConfiguration.phone(requireContext(), region)?.also {
            requireArguments().putString("phone", it)
        }
        val target = getString(R.string.toDispatch) + resources.getStringArray(R.array.region)[region] + "."
        // ponytail: retain the published 70-character estimate; actual carrier segmentation is separate.
        val count = "${body.length} ${getString(R.string.smsCountChar)} ${1 + body.length / 70} ${getString(R.string.smsCountMsg)}"
        val text = buildAnnotatedString {
            withStyle(SpanStyle(color = Color.Blue)) { append(target) }
            append("\n\n$body\n\n")
            withStyle(SpanStyle(color = Color.Gray)) { append(count) }
        }
        return fragmentContent {
            IntegrationTheme {
                AppDialogContent(getString(R.string.suc), buttons = {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { decide { DispatchResult.CANCELLED } }, modifier = Modifier.testTag("dispatch-cancel")) { Text(getString(R.string.ret), color = colorResource(R.color.OldPrimary)) }
                                TextButton(onClick = { decide {
                                    try {
                                        launchComposer(intent(requireNotNull(phone), body))
                                        DispatchResult.OPENED
                                    } catch (_: ActivityNotFoundException) {
                                        Toast.makeText(requireContext(), R.string.smsAppUnavailable, Toast.LENGTH_LONG).show()
                                        DispatchResult.UNAVAILABLE
                                    }
                                } }, enabled = phone != null, modifier = Modifier.testTag("dispatch-confirm")) { Text(getString(R.string.ok)) }
                            }
                        }
                }) {
                    Text(text, style = LocalTextStyle.current.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Content),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).testTag("dispatch-summary"))
                }
            }
        }
    }
    companion object {
        fun intent(phone: String, body: String): Intent {
            require(body.isNotBlank())
            require(Regex("^\\+[1-9]\\d{7,14}$").matches(phone))
            return Intent(Intent.ACTION_VIEW, Uri.fromParts("sms", phone, null))
                .putExtra("sms_body", body)
        }
        @JvmStatic fun show(fragment: Fragment, body: String) {
            if (body.isBlank() || fragment.parentFragmentManager.findFragmentByTag("dispatch-confirmation") != null) return
            val region = fragment.requireContext().getSharedPreferences("Settings", Context.MODE_PRIVATE).getInt("merhav", 0)
            val phone = DispatchConfiguration.phone(fragment.requireContext(), region)
            if (phone == null) {
                fragment.dispatchProgress(DispatchStage.CONFIGURATION_UNAVAILABLE)
                Toast.makeText(fragment.requireContext(), R.string.dispatchConfigurationUnavailable, Toast.LENGTH_LONG).show()
                DispatchConfiguration.retry(fragment.requireActivity().application)
                return
            }
            DispatchConfirmation().apply { arguments = Bundle().apply {
                putInt("region", region)
                putString("body", body)
                putString("phone", phone)
                putString("dispatch_type", fragment.dispatchType()?.name)
            } }
                .show(fragment.parentFragmentManager, "dispatch-confirmation")
            fragment.dispatchProgress(DispatchStage.PREVIEW_REACHED)
        }
    }
}
