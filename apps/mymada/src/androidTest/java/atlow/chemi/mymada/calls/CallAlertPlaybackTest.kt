package atlow.chemi.mymada.calls

import android.media.AudioManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.R
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CallAlertPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val audio = context.getSystemService(AudioManager::class.java)
    private val settings = context.getSharedPreferences("Settings", 0)
    private val alert = Uri.parse("android.resource://${context.packageName}/${R.raw.alert}")
    private fun player(owner: CallAlertPlayback) = CallAlertPlayback::class.java.getDeclaredField("player")
        .apply { isAccessible = true }.get(owner) as MediaPlayer?

    private val results = mutableListOf<PlaybackResult>()

    private fun fixture(check: (CallAlertPlayback, Int, Int) -> Unit) {
        val original = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val selected = if (original == 1) 2 else 1
        val saved = settings.all
        val owner = CallAlertPlayback(context) { results += it }
        try {
            settings.edit().putBoolean("volumeApp", true).putInt("volumeAppNum", selected).commit()
            check(owner, original, selected)
        } finally {
            instrumentation.runOnMainSync { owner.stop() }
            audio.setStreamVolume(AudioManager.STREAM_ALARM, original, 0)
            settings.edit().apply {
                for (key in listOf("volumeApp", "volumeAppNum")) {
                    when (val value = saved[key]) {
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        else -> remove(key)
                    }
                }
            }.commit()
        }
    }

    @Test fun completionFailureAndLoopStopRestoreVolume() = fixture { owner, original, selected ->
        val attributes = callAlertAudioAttributes()
        assertEquals(AudioAttributes.USAGE_ALARM, attributes.usage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SONIFICATION, attributes.contentType)
        if (Build.VERSION.SDK_INT >= 29) assertTrue(attributes.areHapticChannelsMuted())
        instrumentation.runOnMainSync {
            owner.play(alert, false)
            val completed = requireNotNull(player(owner))
            assertTrue(completed.isPlaying)
            assertFalse(completed.isLooping)
            assertEquals(selected, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            owner.onCompletion(completed)
            assertNull(player(owner))
            assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))

            owner.play(Uri.parse("file:///missing-call-alert-playback"), false)
            val fallback = requireNotNull(player(owner))
            assertTrue(fallback.isPlaying)
            assertFalse(fallback.isLooping)
            assertEquals(selected, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            owner.onCompletion(fallback)
            assertNull(player(owner))
            assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))

            owner.play(alert, true)
            val failed = requireNotNull(player(owner))
            assertTrue(failed.isLooping)
            assertTrue(owner.onError(failed, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0))
            assertNull(player(owner))
            assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))

            owner.play(alert, true)
            assertTrue(requireNotNull(player(owner)).isPlaying)
            owner.stop()
            owner.stop()
            assertNull(player(owner))
            assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            assertEquals(listOf(PlaybackResult.STARTED, PlaybackResult.FALLBACK, PlaybackResult.STARTED,
                PlaybackResult.FAILED, PlaybackResult.STARTED), results)
        }
    }

    @Test fun customPlaybackErrorFallsBackOnceAndIgnoresOldCallbacks() = fixture { owner, original, selected ->
        val custom = java.io.File.createTempFile("custom-alert", ".mp3", context.cacheDir)
        try {
            context.resources.openRawResource(R.raw.alert).use { source ->
                custom.outputStream().use { source.copyTo(it) }
            }
            instrumentation.runOnMainSync {
                owner.play(Uri.fromFile(custom), true)
                val failed = requireNotNull(player(owner))
                assertTrue(failed.isPlaying)
                owner.onError(failed, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
                val fallback = requireNotNull(player(owner))
                assertNotSame(failed, fallback)
                assertTrue(fallback.isPlaying)
                assertTrue(fallback.isLooping)
                assertEquals(selected, audio.getStreamVolume(AudioManager.STREAM_ALARM))
                owner.onError(failed, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
                owner.onCompletion(failed)
                assertSame(fallback, player(owner))
                owner.onError(fallback, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
                assertEquals(listOf(PlaybackResult.STARTED, PlaybackResult.FALLBACK, PlaybackResult.FAILED), results)
                assertNull(player(owner))
                assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            }
        } finally { custom.delete() }
    }

    @Test fun replacementIgnoresStaleCallbacksAndOtherOwnerKeepsPlaying() = fixture { owner, original, selected ->
        instrumentation.runOnMainSync {
            owner.play(alert, true)
            val replaced = requireNotNull(player(owner))
            owner.play(alert, true)
            val current = requireNotNull(player(owner))
            assertNotSame(replaced, current)
            owner.onCompletion(replaced)
            assertTrue(owner.onError(replaced, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0))
            assertSame(current, player(owner))
            assertTrue(current.isPlaying)
            assertEquals(selected, audio.getStreamVolume(AudioManager.STREAM_ALARM))

            // The other owner opts out of volume changes, but retains independent playback.
            settings.edit().putBoolean("volumeApp", false).commit()
            val other = CallAlertPlayback(context)
            try {
                other.play(alert, true)
                owner.stop()
                assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
                assertTrue(requireNotNull(player(other)).isPlaying)
                other.stop()
                assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            } finally { other.stop() }
        }
    }

    @Test fun overrideIsClampedAndDisabledOverrideLeavesLaterVolumeAlone() = fixture { owner, original, selected ->
        instrumentation.runOnMainSync {
            settings.edit().putInt("volumeAppNum", Int.MAX_VALUE).commit()
            owner.play(alert, true)
            assertEquals(audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), audio.getStreamVolume(AudioManager.STREAM_ALARM))
            owner.stop()
            assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            settings.edit().putBoolean("volumeApp", false).commit()
            owner.play(alert, true)
            assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            audio.setStreamVolume(AudioManager.STREAM_ALARM, selected, 0)
            owner.stop()
            assertEquals(selected, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        }
    }

    @Test fun realNonLoopingPlaybackCompletesAndRestoresVolume() = fixture { owner, original, _ ->
        val completed = CountDownLatch(1)
        var failure: String? = null
        instrumentation.runOnMainSync {
            owner.play(alert, false)
            val active = requireNotNull(player(owner))
            assertTrue(active.isPlaying)
            active.setOnCompletionListener {
                owner.onCompletion(it)
                completed.countDown()
            }
            active.setOnErrorListener { failed, what, extra ->
                failure = "MediaPlayer error $what/$extra"
                owner.onError(failed, what, extra)
                completed.countDown()
                true
            }
            active.seekTo((active.duration - 250).coerceAtLeast(0))
        }
        assertTrue("Natural completion must arrive", completed.await(10, TimeUnit.SECONDS))
        instrumentation.runOnMainSync {
            assertNull(failure)
            assertNull(player(owner))
            assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        }
    }
}
