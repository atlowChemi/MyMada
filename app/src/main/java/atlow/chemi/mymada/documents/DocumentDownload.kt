package atlow.chemi.mymada.documents

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection

internal suspend fun downloadDocument(connection: HttpURLConnection, destination: File): Unit = withContext(Dispatchers.IO) {
    try {
        connection.connectTimeout = 30_000
        connection.readTimeout = 30_000
        connection.instanceFollowRedirects = false
        if (connection.responseCode != HttpURLConnection.HTTP_OK) {
            throw IOException("Document download failed: HTTP ${connection.responseCode}")
        }
        connection.inputStream.use { input ->
            destination.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    output.write(buffer, 0, count)
                }
            }
        }
        ensureActive()
        if (connection.contentLengthLong >= 0 && destination.length() != connection.contentLengthLong) {
            throw IOException("Incomplete document download")
        }
    } finally {
        connection.disconnect()
    }
}
