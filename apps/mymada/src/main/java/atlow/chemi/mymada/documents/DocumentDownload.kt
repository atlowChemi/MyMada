package atlow.chemi.mymada.documents

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.io.EOFException

internal enum class DownloadCategory { NETWORK, TIMEOUT, HTTP, INCOMPLETE, STORAGE, VALIDATION }
internal class DownloadFailure(val category: DownloadCategory, cause: IOException? = null) : IOException(category.name, cause)

internal suspend fun downloadDocument(connection: HttpURLConnection, destination: File): Unit = withContext(Dispatchers.IO) {
    var stage = DownloadCategory.NETWORK
    try {
        connection.connectTimeout = 30_000
        connection.readTimeout = 30_000
        connection.instanceFollowRedirects = false
        if (connection.responseCode != HttpURLConnection.HTTP_OK) {
            throw DownloadFailure(DownloadCategory.HTTP)
        }
        connection.inputStream.use { input ->
            stage = DownloadCategory.STORAGE
            destination.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    ensureActive()
                    stage = DownloadCategory.NETWORK
                    val count = input.read(buffer)
                    stage = DownloadCategory.STORAGE
                    if (count == -1) break
                    output.write(buffer, 0, count)
                }
            }
            stage = DownloadCategory.NETWORK
        }
        ensureActive()
        if (connection.contentLengthLong >= 0 && destination.length() != connection.contentLengthLong) {
            throw DownloadFailure(DownloadCategory.INCOMPLETE)
        }
    } catch (error: IOException) {
        if (error is DownloadFailure) throw error
        throw DownloadFailure(when (error) {
            is SocketTimeoutException -> DownloadCategory.TIMEOUT
            is EOFException -> DownloadCategory.INCOMPLETE
            else -> stage
        }, error)
    } finally {
        connection.disconnect()
    }
}
