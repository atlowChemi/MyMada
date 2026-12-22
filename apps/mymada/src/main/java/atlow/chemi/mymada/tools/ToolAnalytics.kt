package atlow.chemi.mymada.tools

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import atlow.chemi.mymada.integrations.SdkAnalytics

internal enum class Usage { CALCULATION, TIMER, SEARCH, OPEN }

/** Main-thread callbacks only. Pending edits retain neither the screen nor its input. */
internal object ToolAnalytics {
    private val handler = Handler(Looper.getMainLooper())
    private val lastUse = mutableMapOf<Pair<Tool, Usage>, Long>()

    @androidx.annotation.VisibleForTesting
    fun reset() {
        handler.removeCallbacksAndMessages(null)
        lastUse.clear()
    }

    fun selected(context: Context, previousId: Int, nextId: Int) {
        val previous = toolOptions.firstOrNull { it.menuId == previousId } ?: return
        val next = toolOptions.firstOrNull { it.menuId == nextId } ?: return
        if (previous == next) return
        SdkAnalytics.event(context, "tool_selected", Bundle().apply {
            putString("tool_name", next.name.lowercase())
            putString("previous_tool", previous.name.lowercase())
        })
    }

    fun edited(context: Context, tool: Tool, valid: Boolean) {
        handler.removeCallbacksAndMessages(tool)
        if (!valid) return
        val app = context.applicationContext
        handler.postAtTime({
            used(app, tool, if (tool == Tool.DICTIONARY) Usage.SEARCH else Usage.CALCULATION)
        }, tool, SystemClock.uptimeMillis() + 2_000)
    }

    fun used(context: Context, tool: Tool, usage: Usage) {
        handler.removeCallbacksAndMessages(tool)
        val now = SystemClock.elapsedRealtime()
        val episode = tool to usage
        lastUse[episode]?.let { if (now - it < 30_000) return }
        lastUse[episode] = now
        SdkAnalytics.event(context, "tool_used", Bundle().apply {
            putString("tool_name", tool.name.lowercase())
            putString("usage_type", usage.name.lowercase())
        })
    }

    private val publishedId = Regex("[A-Za-z0-9_:.~-]{1,100}")

    fun dictionaryOpened(context: Context, id: String, searched: Boolean) {
        used(context, Tool.DICTIONARY, Usage.OPEN)
        SdkAnalytics.event(context, "dictionary_entry_opened", Bundle().apply {
            if (publishedId.matches(id)) putString("entry_id", id)
            putString("open_source", if (searched) "search" else "browse")
        })
    }
}
