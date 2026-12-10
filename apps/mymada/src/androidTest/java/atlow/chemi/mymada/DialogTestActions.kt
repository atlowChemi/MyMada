package atlow.chemi.mymada

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry

/** Real accessible actions, also usable by audio tests whose Compose clock never idles. */
internal fun clickDialogAction(tag: String): Boolean {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    automation.serviceInfo = automation.serviceInfo.apply {
        flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
    }
    fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.viewIdResourceName == tag && node.isVisibleToUser && node.isEnabled) return node
        repeat(node.childCount) { find(node.getChild(it))?.let { return it } }
        return null
    }
    return find(automation.rootInActiveWindow)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
}

internal fun awaitDialogAction(tag: String) {
    val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
    while (android.os.SystemClock.elapsedRealtime() < deadline) {
        if (clickDialogAction(tag)) return
        android.os.SystemClock.sleep(50)
    }
    throw AssertionError("Visible, enabled dialog action not found: $tag")
}
