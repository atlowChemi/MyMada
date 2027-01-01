package atlow.chemi.mymada.helpers

import android.content.SharedPreferences

/** AndroidX edit(commit = true) discards the result needed by recovery and retry paths. */
@Suppress("UseKtx")
internal inline fun SharedPreferences.commitChanges(changes: SharedPreferences.Editor.() -> Unit): Boolean =
    edit().apply(changes).commit()
