package dev.nostafobic.qefto

import dev.nostafobic.qefto.cloud.ChannelMessage
import dev.nostafobic.qefto.cloud.CloudBackend
import dev.nostafobic.qefto.cloud.CloudTransferException
import java.io.File

/** A Telegram channel in memory, for what Switch sends and brings back. */
internal class MemoryChannel : CloudBackend {
    override val maxPart: Long = 1L shl 30
    private val ids = java.util.concurrent.atomic.AtomicLong(100)
    private val texts = sortedMapOf<Long, String>()
    val documents = sortedMapOf<Long, ByteArray>()
    /** Telegram refuses files while this is on, and has no answer to anything while [away] is. */
    var broken = false
    var away = false
    private fun there() { if (away) throw CloudTransferException("offline") }
    override suspend fun sendText(text: String): Long { there(); return ids.incrementAndGet().also { synchronized(this) { texts[it] = text } } }
    override suspend fun sendFile(file: File, caption: String?, progress: (Long) -> Unit): Long {
        there()
        if (broken) throw CloudTransferException("no")
        progress(file.length())
        return ids.incrementAndGet().also { synchronized(this) { documents[it] = file.readBytes(); caption?.let { c -> texts[it] = c } } }
    }
    override suspend fun messages() = synchronized(this) { (texts.keys + documents.keys).sorted().map { ChannelMessage(it, texts[it], it in documents, 0) } }
    override suspend fun fetch(id: Long, progress: (Long) -> Unit): File { there(); return File.createTempFile("qefto-dl", ".bin").apply { writeBytes(synchronized(this@MemoryChannel) { documents[id] } ?: throw CloudTransferException("missing")); deleteOnExit() } }
    override suspend fun release(id: Long) {}
    override suspend fun delete(ids: List<Long>) { synchronized(this) { ids.forEach { texts.remove(it); documents.remove(it) } } }
    override suspend fun texts(after: Long) = synchronized(this) { texts.filterKeys { it > after }.toList() }
    override suspend fun pinned(): Pair<Long, String>? = null
    override suspend fun pin(id: Long) {}
}
