package atlow.chemi.mymada.tools.vitals

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.io.path.createTempDirectory

/** Pure range/input contract: no Android runtime required. */
class VitalsTest {
    @Test fun boundariesAndMalformedData() {
        for (age in nativeVitals) for (range in listOf(age.pulse, age.breath, age.systolic, age.diastolic)) {
            assertEquals(false, range.contains((range.low - 1).toString()))
            assertEquals(true, range.contains(range.low.toString()))
            assertEquals(true, range.contains(range.high.toString()))
            assertEquals(false, range.contains((range.high + 1).toString()))
            assertNull(range.contains(""))
            assertEquals(false, range.contains("NaN"))
        }
        val adult = nativeVitals[0]
        assertEquals(true, adult.pulse.contains("60"))
        for ((sys, dia, good) in listOf(Triple("119","90",false), Triple("120","90",true),
            Triple("120","60",true), Triple("121","60",false), Triple("89","59",false))) {
            assertEquals(good to good, pressureStatus(sys, dia, adult))
        }
        assertEquals(null to null, pressureStatus("", "80", adult))
        assertEquals(true to null, pressureStatus("120", "", adult))
        assertEquals(false to false, pressureStatus("999", "80", adult))
        assertEquals(true, nativeVitals[2].pulse.contains("125"))
        for (input in listOf("", "0", "125", "999", "001")) assertTrue(validVitalInput(input))
        for (input in listOf("1000", "-1", "1.5", "1e2", "１２", " 60 ")) assertFalse(validVitalInput(input))
    }

    @Test fun onlyCompleteNewerSnapshotsReplaceOfflineRanges() {
        val directory = createTempDirectory().toFile()
        fun store() = VitalsStore(directory)
        fun response(text: String, status: Int = 200) = object : HttpURLConnection(URL("https://fixture.invalid")) {
            override fun getResponseCode() = status
            override fun getInputStream() = text.byteInputStream()
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
        }
        fun age(low: Int) = """{"pulse":{"low":$low,"high":150},"breathing":{"low":15,"high":28},
            "systolic":{"low":80,"high":130},"diastolic":{"low":45,"high":85}}"""
        fun snapshot(revision: Int, adult: Int) =
            """{"revision":$revision,"ranges":{"adult":${age(adult)},"child":${age(81)},"baby":${age(101)}}}"""
        try {
            assertEquals(nativeVitals, store().refresh { throw IOException("offline") })
            val first = response(snapshot(2, 71))
            val saved = store().refresh { first }
            assertNull(first.getRequestProperty("If-None-Match"))
            assertEquals(listOf(71, 81, 101), saved.map { it.pulse.low })
            assertEquals(saved, store().cached())
            val unchanged = response("", 304)
            assertEquals(saved, store().refresh { unchanged })
            assertEquals("\"vitals-2\"", unchanged.getRequestProperty("If-None-Match"))
            assertEquals(saved, store().refresh { throw IOException("offline") })
            val newer = snapshot(3, 72)
            assertEquals(saved, store().refresh { response(newer, 500) })
            for (bad in listOf(snapshot(1, 73), snapshot(2, 73), newer.dropLast(1), newer + " ".repeat(8192),
                newer.replace("baby", "extra"), newer.replace("diastolic", "missing"),
                newer.replace("\"revision\":3", "\"revision\":3,\"extra\":true")) +
                listOf("null", "\"101\"", "151", "-1", "NaN", "101.5", "Infinity", "2147483648")
                    .map { newer.replace("101", it) }) {
                assertEquals(saved, store().refresh { response(bad) })
                assertEquals(saved, store().cached())
            }
            assertEquals(72, store().refresh { response(newer) }.first().pulse.low)
            directory.resolve("vitals.json").writeText("{}")
            assertEquals(nativeVitals, store().cached())
            val recovery = response(newer)
            assertEquals(72, store().refresh { recovery }.first().pulse.low)
            assertNull(recovery.getRequestProperty("If-None-Match"))
        } finally { directory.deleteRecursively() }
    }
}
