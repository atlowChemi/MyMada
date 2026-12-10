package dev.mymada.syncular

/** Internal only: SyncularClient owns every handle and synchronizes its lifetime. */
internal object Native {
    init { System.loadLibrary("syncular_jni") }
    external fun open(config: ByteArray): Long
    external fun command(handle: Long, json: ByteArray): ByteArray?
    external fun pollHeaders(handle: Long): ByteArray?
    external fun pollEvent(handle: Long, timeoutMillis: Long): ByteArray?
    external fun answerHeaders(handle: Long, id: Long, json: ByteArray): ByteArray?
    external fun beginClose(handle: Long)
    external fun close(handle: Long)
}
