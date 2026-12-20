package atlow.chemi.mymada.tools.vitals

import atlow.chemi.mymada.BuildConfig
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.Strictness
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

private data class Snapshot(val revision: Long, val ranges: List<VitalRanges>)

private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()

private fun parse(json: String): Snapshot {
    fun JsonObject.number(key: String): Long {
        val value = getAsJsonPrimitive(key)
        require(value.isNumber)
        return value.asBigDecimal.longValueExact()
    }
    val root = gson.fromJson(json, JsonObject::class.java)
    require(root.keySet() == setOf("revision", "ranges"))
    val revision = root.number("revision")
    require(revision > 0)
    val ages = listOf("adult", "child", "baby")
    val ranges = root.getAsJsonObject("ranges")
    require(ranges.keySet() == ages.toSet())
    return Snapshot(revision, ages.map { age ->
        val group = ranges.getAsJsonObject(age)
        require(group.keySet() == setOf("pulse", "breathing", "systolic", "diastolic"))
        fun range(key: String): VitalRange {
            val pair = group.getAsJsonObject(key)
            require(pair.keySet() == setOf("low", "high"))
            val low = pair.number("low")
            val high = pair.number("high")
            require(low >= 0 && low <= high && high <= Int.MAX_VALUE)
            return VitalRange(low.toInt(), high.toInt())
        }
        VitalRanges(range("pulse"), range("breathing"), range("systolic"), range("diastolic"))
    })
}

private fun InputStream.snapshotText(): String = use {
    val bytes = ByteArray(8193)
    var size = 0
    while (size < bytes.size) {
        val count = read(bytes, size, bytes.size - size)
        if (count < 0) break
        size += count
    }
    require(size < bytes.size)
    bytes.decodeToString(0, size, throwOnInvalidSequence = true)
}

internal class VitalsStore(private val directory: File) {
    private val file = File(directory, "vitals.json")
    private fun read() = try { parse(file.inputStream().snapshotText()) } catch (_: Exception) { null }
    fun cached() = read()?.ranges ?: nativeVitals

    fun refresh(open: () -> HttpURLConnection = {
        URL(BuildConfig.BACKEND_URL + "/api/vitals").openConnection() as HttpURLConnection
    }): List<VitalRanges> {
        val previous = read()
        try {
            val connection = open()
            val json = try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                previous?.let { connection.setRequestProperty("If-None-Match", "\"vitals-${it.revision}\"") }
                if (connection.responseCode != 200) return cached()
                connection.inputStream.snapshotText()
            } finally { connection.disconnect() }
            val next = parse(json)
            // Another calculator instance may have completed a newer request first.
            synchronized(VitalsStore::class.java) {
                val current = read()
                if (current != null && current.revision >= next.revision) return current.ranges
                val temp = File.createTempFile("vitals-", ".tmp", directory)
                try {
                    temp.writeText(json)
                    check(temp.renameTo(file))
                } finally { temp.delete() }
            }
            return next.ranges
        } catch (_: Exception) {
            return cached()
        }
    }
}
