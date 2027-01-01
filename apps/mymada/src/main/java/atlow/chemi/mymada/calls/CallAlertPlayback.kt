package atlow.chemi.mymada.calls

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.net.toUri
import atlow.chemi.mymada.BuildConfig
import atlow.chemi.mymada.R

internal fun callAlertVibrationPattern() = longArrayOf(0, 900, 200, 900, 200, 900, 200, 900, 200, 900, 200)

internal fun callAlertTimeoutMillis(seconds: String?): Long =
    (seconds?.toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong()) ?: 6L) * 1000

private fun bundledAlertUri(packageName: String) = "android.resource://$packageName/${R.raw.alert}"

internal fun AlertDecision.alertSoundUri(packageName: String) =
    if (customSound) ringtone else bundledAlertUri(packageName)

internal fun callAlertAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
    .apply {
        // The caller owns the waveform; ringtone haptics must not supersede it (#285).
        if (Build.VERSION.SDK_INT >= 29) setHapticChannelsMuted(true)
    }
    .build()

/** One owner's sound only; its window, timer and vibration remain with the caller. */
@MainThread
internal class CallAlertPlayback(context: Context,
    private val report: (PlaybackResult) -> Unit = {}) : MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener {
    private val application = context.applicationContext
    private val audio = application.getSystemService(AudioManager::class.java)
    private var player: MediaPlayer? = null
    private var originalVolume: Int? = null
    private val bundled = bundledAlertUri(application.packageName).toUri()
    private var fallbackLoop: Boolean? = null
    private var fallingBack = false

    fun play(uri: Uri, loop: Boolean) {
        stop()
        fallbackLoop = if (uri != bundled) loop else null
        val next = MediaPlayer()
        player = next
        try {
            val preferences = application.getSharedPreferences("Settings", 0)
            if (preferences.getBoolean("volumeApp", true)) {
                originalVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                audio.setStreamVolume(AudioManager.STREAM_ALARM, preferences.getInt("volumeAppNum", max).coerceIn(0, max), 0)
            }
            next.setDataSource(application, uri)
            next.setAudioAttributes(callAlertAudioAttributes())
            next.isLooping = loop
            next.setOnCompletionListener(this)
            next.setOnErrorListener(this)
            next.prepare()
            next.start()
            report(if (fallingBack) PlaybackResult.FALLBACK else PlaybackResult.STARTED)
        } catch (error: Exception) {
            // Player errors can quote the selected ringtone URI.
            Log.w("CallAlertPlayback", "Cannot play call alert", error.takeIf { BuildConfig.DEBUG })
            failedPlayback()
        }
    }

    override fun onCompletion(completed: MediaPlayer) {
        if (player === completed) stop()
    }

    override fun onError(failed: MediaPlayer, what: Int, extra: Int): Boolean {
        if (player === failed) failedPlayback()
        return true
    }

    private fun failedPlayback() {
        val loop = fallbackLoop
        stop()
        if (loop == null) return report(PlaybackResult.FAILED)
        fallingBack = true
        try { play(bundled, loop) } finally { fallingBack = false }
    }

    fun stop() {
        fallbackLoop = null
        player?.release(); player = null
        // Preserve the existing per-owner snapshot policy, including overlapping owners.
        originalVolume?.let { audio.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) }
        originalVolume = null
    }
}
