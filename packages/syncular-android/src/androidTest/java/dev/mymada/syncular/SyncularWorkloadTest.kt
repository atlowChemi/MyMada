package dev.mymada.syncular

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Offline JNI/SQLite workload; timings are evidence, never pass/fail thresholds. */
class SyncularWorkloadTest {
    @Test fun localMutationsReadsAndReopen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("nativeBenchmark") == "true")
        val schema = JSONObject("""{"version":1,"tables":[{"name":"note","primaryKey":"id","columns":[{"name":"id","type":"string","nullable":false},{"name":"list_id","type":"string","nullable":false},{"name":"title","type":"string","nullable":false}],"scopes":[{"pattern":"list:{list_id}"}]}]}""")
        // One excluded warm-up and five fresh databases per invocation.
        repeat(6) { sample ->
            val directory = File(instrumentation.targetContext.cacheDir, "workload-$sample")
            directory.deleteRecursively()
            check(directory.mkdirs())
            val config = JSONObject().put("schema", schema).put("clientId", "workload")
                .put("dbPath", File(directory, "replica.db").absolutePath)
            val timings = JSONObject().put("sample", sample).put("warmup", sample == 0)
            fun timed(name: String, block: () -> Unit) {
                val cpu = Process.getElapsedCpuTime()
                val start = SystemClock.elapsedRealtimeNanos()
                block()
                timings.put(name, JSONObject()
                    .put("wall_ms", (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0)
                    .put("process_cpu_ms", Process.getElapsedCpuTime() - cpu))
            }
            try {
                SyncularClient().use { client ->
                    client.command("create", config)
                    timed("mutate") {
                        repeat(100) { id ->
                            client.command("mutate", JSONObject().put("mutations", JSONArray().put(
                                JSONObject().put("op", "upsert").put("table", "note").put("values",
                                    JSONObject().put("id", "$id").put("list_id", "shared").put("title", "שלום 🩺 $id")))))
                        }
                    }
                    assertEquals(100, client.command("pendingCommitIds").getJSONArray("ids").length())
                    timed("read") {
                        repeat(20) {
                            val rows = client.command("readRows", JSONObject().put("table", "note")).getJSONArray("rows")
                            assertEquals(100, rows.length())
                            repeat(rows.length()) { index ->
                                val values = rows.getJSONObject(index).getJSONObject("values")
                                assertEquals("שלום 🩺 ${values.getString("id")}", values.getString("title"))
                            }
                        }
                    }
                }
                timed("reopen") {
                    SyncularClient().use { client ->
                        client.command("create", config)
                        assertEquals(100, client.command("pendingCommitIds").getJSONArray("ids").length())
                        assertEquals(100, client.command("readRows", JSONObject().put("table", "note"))
                            .getJSONArray("rows").length())
                    }
                }
                instrumentation.sendStatus(2, Bundle().apply { putString("native_workload", timings.toString()) })
            } finally {
                directory.deleteRecursively()
            }
        }
    }
}
