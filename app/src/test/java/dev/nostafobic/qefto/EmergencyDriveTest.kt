package dev.nostafobic.qefto

import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.phonecopy.EmergencyFile
import dev.nostafobic.qefto.phonecopy.EmergencyWriter
import dev.nostafobic.qefto.phonecopy.FolderShelf
import dev.nostafobic.qefto.phonecopy.PhoneCard
import dev.nostafobic.qefto.phonecopy.Source
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * 3.0.0 (docs/v3/07-emergency-file.md › Done when): 10 GB to a real drive and back, one file of it longer than FAT32 takes. Only
 * where QEFTO_DRIVE names a mounted drive (and QEFTO_DRIVE_GB how much, 10 if it isn't said; QEFTO_DRIVE_KEEP leaves it there); everywhere else it's skipped.
 */
class EmergencyDriveTest {
    /** The same bytes each time for the same [seed], made as they're read: each by its place alone, however it's read. */
    private class Made(private val seed: Long, private val size: Long) : InputStream() {
        private var at = 0L
        private fun word(n: Long): Long { var x = (n + 1) * -0x61c8864680b583ebL + seed * 0x2545F4914F6CDD1DL; x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L; x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L; return x xor (x ushr 31) }
        override fun read(): Int = error("in blocks")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= size) return -1
            val n = minOf(len.toLong(), size - at).toInt()
            var i = 0
            while (i < n) { var v = word(at / 8) ushr (at % 8 * 8).toInt(); var k = (at % 8).toInt(); while (k < 8 && i < n) { b[off + i++] = v.toByte(); v = v ushr 8; k++; at++ } }
            return n
        }
    }
    private class Digest : OutputStream() { val of: MessageDigest = CloudCrypto.sha256(); override fun write(b: Int) = of.update(b.toByte()); override fun write(b: ByteArray, off: Int, len: Int) = of.update(b, off, len) }
    private fun sum(s: InputStream) = Digest().also { s.copyTo(it, 1 shl 16) }.of.digest().toList()

    @Test fun theMadeBytesAreTheSameHoweverTheyAreRead() {
        val whole = ByteArray(5_000).also { Made(7, 5_000).read(it, 0, it.size) }
        val pieces = Made(7, 5_000).let { s -> val out = java.io.ByteArrayOutputStream(); val b = ByteArray(37); while (true) { val n = s.read(b, 0, b.size); if (n < 0) break; out.write(b, 0, n) }; out.toByteArray() }
        org.junit.Assert.assertArrayEquals(whole, pieces)
    }

    @Test fun tenGigabytesGoToADriveAndBack() {
        val drive = System.getenv("QEFTO_DRIVE")?.let(::File); assumeTrue(drive != null && drive.isDirectory)
        val gb = System.getenv("QEFTO_DRIVE_GB")?.toLong() ?: 10L
        val mb = 1L shl 20
        // Half of it is one long video; the rest photos and a few larger things, and no size a round one.
        val sizes = listOf(gb * 512 * mb + 12_345) + List(40) { 3 * mb + it * 7_001 } + List((gb * 384 / 700).toInt().coerceAtLeast(1)) { 700 * mb + 1 + it } + List(3) { 1L + it }
        val folder = File(drive, "Qefto emergency 2026-12-30").apply { deleteRecursively() }
        val key = CloudCrypto.randomKey(); val lock = EmergencyFile.ownLock("a long sentence".toCharArray(), key, CloudCrypto.Kdf(memoryKiB = 8 * 1024, iterations = 1))
        fun sources() = sizes.mapIndexed { i, n -> Source(EmergencyFile.FILE, "file $i", n, 1_700_000_000_000L + i) { Made(i + 1L, n) } }
        val began = System.nanoTime(); fun seconds() = (System.nanoTime() - began) / 1_000_000_000
        val list = runBlocking { EmergencyWriter(FolderShelf(folder), key, lock, PhoneCard("0123456789abcdef", "Galaxy A54", 34, 1), true, 1, "Read me").write(sources()) }
        println("written and read back: ${list.bytes / mb} MB in ${list.pieces.size} pieces, ${seconds()} s")
        assertTrue(list.whole); assertEquals(0, list.missed); assertTrue("no piece over 2 GB", folder.listFiles()!!.all { it.length() < 2_000_000_000L }); assertTrue("the video is in several", list.items[0].extents.size >= 2 || gb < 4)
        val found = EmergencyFile.find(FolderShelf(folder))
        EmergencyFile.open(found, found.lock.open("a long sentence".toCharArray())).use { r ->
            assertEquals(sizes, r.list.items.map { it.size }); assertTrue(r.look().whole)
            r.list.items.forEachIndexed { i, item -> assertEquals("file $i", sum(Made(i + 1L, sizes[i])), Digest().also { r.read(item, it) }.of.digest().toList()) }
        }
        println("and everything compared: ${seconds()} s")
        if (System.getenv("QEFTO_DRIVE_KEEP") == null) folder.deleteRecursively()
    }
}
