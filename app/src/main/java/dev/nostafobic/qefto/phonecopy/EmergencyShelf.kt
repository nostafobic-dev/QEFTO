package dev.nostafobic.qefto.phonecopy

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.CRC32

/** Part of an open file: [length] bytes from [start]. [done]: what closing it means. */
internal class ChannelBytes(private val channel: FileChannel, private val start: Long = 0, length: Long = -1, private val done: () -> Unit = { channel.close() }) : Bytes {
    override val size: Long = if (length >= 0) length else channel.size()
    override fun read(at: Long, into: ByteArray, off: Int, len: Int): Int = if (at >= size) -1 else channel.read(ByteBuffer.wrap(into, off, minOf(len.toLong(), size - at).toInt()), start + at)
    override fun close() = done()
}

/** A file being written, as Android hands it out or opened here. */
internal class StreamSink(private val out: FileOutputStream, private val done: () -> Unit = {}) : Sink() {
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
    override fun sync() = out.fd.sync()
    override fun close() { try { out.close() } finally { done() } }
}

/** An emergency file in a folder that can be reached by its path: this phone, or a card with All files access. */
internal class FolderShelf(val folder: File) : Shelf {
    override fun names(): List<String> = folder.list()?.toList() ?: throw IOException("No folder")
    override fun open(name: String): Bytes? = File(folder, name).takeIf { it.isFile }?.let { ChannelBytes(FileInputStream(it).channel) }
    override fun create(name: String): Sink {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("No folder")
        // Made anew, never written over: there are drives where a shorter file keeps the end of the longer one it replaces.
        return StreamSink(FileOutputStream(File(folder, name).also { it.delete() }))
    }
    override fun delete(name: String) { File(folder, name).delete() }
    override fun free(): Long = room(folder)
}

/** What's free where [file] is going to be; its folders may not be there yet. */
internal fun room(file: File): Long = generateSequence(file.absoluteFile) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: -1

/**
 * The whole folder as one .zip, for another device: one file arrives as one file. It isn't squeezed (what's encrypted can't be),
 * so any part can be read where it lies. Sizes are always written in 64 bits, as more than 4 GB needs.
 */
internal class ZipShelf(private val file: File, private val inside: String) : Shelf {
    private class Entry(val name: ByteArray, val at: Long) { var size = 0L; var sum = 0L; val from: Long get() = at + 30 + name.size + 20 }
    private val all = LinkedHashMap<String, Entry>()
    private var tail = 0L
    override val once = true

    override fun names(): List<String> = all.keys.toList()
    override fun open(name: String): Bytes? = all[name]?.let { e -> ChannelBytes(FileInputStream(file).channel, e.from, e.size) }
    override fun delete(name: String) = throw IOException("A .zip only grows")
    override fun free(): Long = room(file)

    override fun create(name: String): Sink {
        file.parentFile?.mkdirs()
        val to = RandomAccessFile(file, "rw")
        if (all.isEmpty()) to.setLength(0)
        val e = Entry("$inside/$name".toByteArray(), tail)
        to.seek(tail)
        to.write(head(e))
        all[name] = e
        return object : Sink() {
            private val crc = CRC32()
            private var open = true
            override fun write(b: ByteArray, off: Int, len: Int) { to.write(b, off, len); crc.update(b, off, len); e.size += len }
            override fun sync() = to.fd.sync()
            override fun close() {
                if (!open) return
                open = false
                e.sum = crc.value; tail = e.from + e.size
                try { to.seek(e.at); to.write(head(e)) } finally { to.close() }
            }
        }
    }

    private class Words(size: Int) {
        private val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        fun two(vararg v: Int) = apply { v.forEach { b.putShort(it.toShort()) } }
        fun four(vararg v: Long) = apply { v.forEach { b.putInt(it.toInt()) } }
        fun eight(vararg v: Long) = apply { v.forEach { b.putLong(it) } }
        fun put(v: ByteArray) = apply { b.put(v) }
        fun array(): ByteArray = b.array()
    }

    // The day is always 1 January 1980, where a zip's calendar begins.
    private fun head(e: Entry) = Words(30 + e.name.size + 20).four(0x04034b50L).two(45, 0x0800, 0, 0, 0x0021).four(e.sum, FULL, FULL).two(e.name.size, 20).put(e.name).two(1, 16).eight(e.size, e.size).array()

    override fun finish() {
        val middle = all.values.map { e -> Words(46 + e.name.size + 28).four(0x02014b50L).two(45, 45, 0x0800, 0, 0, 0x0021).four(e.sum, FULL, FULL).two(e.name.size, 28, 0, 0, 0).four(0, FULL).put(e.name).two(1, 24).eight(e.size, e.size, e.at).array() }
        val size = middle.sumOf { it.size.toLong() }; val n = all.size.toLong()
        RandomAccessFile(file, "rw").use { to ->
            to.seek(tail)
            middle.forEach(to::write)
            to.write(Words(56 + 20 + 22).four(0x06064b50L).eight(44).two(45, 45).four(0, 0).eight(n, n, size, tail).four(0x07064b50L, 0).eight(tail + size).four(1).four(0x06054b50L).two(0, 0, 0xFFFF, 0xFFFF).four(FULL, FULL).two(0).array())
            to.fd.sync()
        }
    }

    companion object { private const val FULL = 0xFFFF_FFFFL }
}

/** An emergency file in a .zip somebody hands over: made by [ZipShelf], or packed anew on a computer without squeezing. */
internal class ZipReading(private val zip: Bytes) : Shelf {
    private class Entry(val at: Long, val size: Long, val squeezed: Boolean)
    private val all: Map<String, Entry> = try { table() } catch (e: IOException) { throw e } catch (e: RuntimeException) { emptyMap() }

    private fun bytes(at: Long, n: Int): ByteBuffer = ByteArray(n).let { b -> if (zip.fill(at, b) < n) throw IOException("Cut short"); ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN) }
    private fun ByteBuffer.two(at: Int) = getShort(at).toInt() and 0xFFFF
    private fun ByteBuffer.four(at: Int) = getInt(at).toLong() and 0xFFFF_FFFFL

    private fun table(): Map<String, Entry> {
        val end = minOf(zip.size, 22L + 0xFFFF).toInt()
        if (end < 22) return emptyMap()
        val last = bytes(zip.size - end, end)
        val k = (end - 22 downTo 0).firstOrNull { last.getInt(it) == 0x06054b50 } ?: return emptyMap()
        var n = last.two(k + 10).toLong(); var size = last.four(k + 12); var at = last.four(k + 16)
        val where = zip.size - end + k - 20
        if (where >= 0) bytes(where, 20).let { l -> if (l.getInt(0) == 0x07064b50) bytes(l.getLong(8), 56).let { z -> if (z.getInt(0) == 0x06064b50) { n = z.getLong(32); size = z.getLong(40); at = z.getLong(48) } } }
        if (size !in 0..(16L shl 20) || n > 100_000) return emptyMap()
        val middle = bytes(at, size.toInt())
        val found = LinkedHashMap<String, Entry>()
        var p = 0
        while (p + 46 <= middle.capacity() && middle.getInt(p) == 0x02014b50) {
            val name = ByteArray(middle.two(p + 28)).also { for (i in it.indices) it[i] = middle.get(p + 46 + i) }
            val extra = middle.two(p + 30)
            var whole = middle.four(p + 24); var packed = middle.four(p + 20); var start = middle.four(p + 42)
            var x = p + 46 + name.size
            val stop = x + extra
            while (x + 4 <= stop) {
                val length = middle.two(x + 2)
                if (middle.two(x) == 1) { var y = x + 4; if (whole == FULL) { whole = middle.getLong(y); y += 8 }; if (packed == FULL) { packed = middle.getLong(y); y += 8 }; if (start == FULL) start = middle.getLong(y) }
                x += 4 + length
            }
            val short = String(name).substringAfterLast('/')
            if (short.isNotEmpty()) found[short] = Entry(start, whole, middle.two(p + 10) != 0)
            p = stop + middle.two(p + 32)
        }
        return found
    }

    override fun names(): List<String> = all.keys.toList()
    override fun open(name: String): Bytes? {
        val e = all[name] ?: return null
        if (e.squeezed) throw EmergencyException(EmergencyException.Why.Squeezed)
        val head = bytes(e.at, 30)
        val from = e.at + 30 + head.two(26) + head.two(28)
        return object : Bytes {
            override val size = e.size
            override fun read(at: Long, into: ByteArray, off: Int, len: Int): Int = if (at >= size) -1 else zip.read(from + at, into, off, minOf(len.toLong(), size - at).toInt())
            override fun close() {}
        }
    }
    override fun create(name: String): Sink = throw IOException("Only read")
    override fun delete(name: String) = throw IOException("Only read")
    override fun free(): Long = -1
    override fun close() = zip.close()

    private companion object { const val FULL = 0xFFFF_FFFFL }
}
