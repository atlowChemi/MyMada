package atlow.chemi.mymada.documents

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.HttpURLConnection
import java.net.URL

class DocumentDownloadTest {
    @Test fun downloadsExactBytesAndRejectsErrorsAndRedirects(): Unit = runBlocking {
        val bytes = "%PDF-1.5\nfixture".toByteArray()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val status = when (exchange.requestURI.path) {
                "/ok" -> 200
                "/redirect" -> 302
                else -> 404
            }
            exchange.responseHeaders.add("Location", "/ok")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val file = File.createTempFile("document-download-", ".pdf")
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            downloadDocument(URL("$base/ok").openConnection() as HttpURLConnection, file)
            assertArrayEquals(bytes, file.readBytes())
            for (path in listOf("missing", "redirect")) {
                try {
                    downloadDocument(URL("$base/$path").openConnection() as HttpURLConnection, file)
                    fail("Non-200 response must fail")
                } catch (_: IOException) {
                    assertArrayEquals(bytes, file.readBytes())
                }
            }
        } finally {
            server.stop(0)
            file.delete()
        }
    }
}
