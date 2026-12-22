package atlow.chemi.mymada

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry

internal object TestShell {
    fun shell(command: String): ByteArray {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }
}
