package dev.nostafobic.qefto

import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudDamagedException
import dev.nostafobic.qefto.cloud.CloudLockedException
import dev.nostafobic.qefto.cloud.Keychain
import dev.nostafobic.qefto.cloud.RecoveryKey
import dev.nostafobic.qefto.phonecopy.Bytes
import dev.nostafobic.qefto.phonecopy.ChannelBytes
import dev.nostafobic.qefto.phonecopy.EmergencyException
import dev.nostafobic.qefto.phonecopy.EmergencyException.Why
import dev.nostafobic.qefto.phonecopy.EmergencyFile
import dev.nostafobic.qefto.phonecopy.EmergencyReader
import dev.nostafobic.qefto.phonecopy.EmergencyWriter
import dev.nostafobic.qefto.phonecopy.FolderShelf
import dev.nostafobic.qefto.phonecopy.PhoneCard
import dev.nostafobic.qefto.phonecopy.Shelf
import dev.nostafobic.qefto.phonecopy.Sink
import dev.nostafobic.qefto.phonecopy.Source
import dev.nostafobic.qefto.phonecopy.ZipReading
import dev.nostafobic.qefto.phonecopy.ZipShelf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** 3.0.0 (docs/v3/07-emergency-file.md › Done when): the file by itself, without Android and without the internet. */
class EmergencyFileTest {
    @get:Rule val temp = TemporaryFolder()
    private val quick = CloudCrypto.Kdf(memoryKiB = 8 * 1024, iterations = 1)
    private val key = CloudCrypto.randomKey()
    private val own = EmergencyFile.ownLock("a long sentence".toCharArray(), key, quick)
    private val card = PhoneCard("0123456789abcdef", "Galaxy A54", 34, 1_000)
    private val mb = 1 shl 20
    private val room = 3L * mb
    private fun bytes(n: Int, seed: Int = n) = ByteArray(n).also { Random(seed.toLong()).nextBytes(it) }
    private fun source(name: String, content: ByteArray, kind: String = EmergencyFile.FILE) = Source(kind, name, content.size.toLong(), 1_700_000_000_000L, open = { content.inputStream() })

    /** Contacts and calls, twenty small photos, a video longer than two pieces, an app. */
    private val things = linkedMapOf("contacts" to bytes(40_000), "calls" to bytes(9_000)) + (1..20).associate { "DCIM/Camera/IMG_$it.jpg" to bytes(300_000 + it) } +
        mapOf("DCIM/Camera/VID_1.mp4" to bytes(7 * mb + 123), "app.one" to bytes(2 * mb), "Documents/letter.pdf" to bytes(1))
    private fun sources(all: Map<String, ByteArray> = things) = all.map { (n, b) -> source(n, b, when (n) { "contacts" -> EmergencyFile.CONTACTS; "calls" -> EmergencyFile.CALLS; "app.one" -> EmergencyFile.APP; else -> EmergencyFile.FILE }) }

    private fun writer(shelf: Shelf, before: EmergencyFile.Listing? = null, lock: EmergencyFile.Lock = own, key: ByteArray = this.key) = EmergencyWriter(shelf, key, lock, card, true, 5_000, "Read me", before = before, room = room)
    private fun make(shelf: Shelf, all: Map<String, ByteArray> = things) = runBlocking { writer(shelf).write(sources(all)) }
    private fun open(shelf: Shelf, pass: String = "a long sentence"): EmergencyReader = EmergencyFile.find(shelf).let { EmergencyFile.open(it, it.lock.open(pass.toCharArray())) }
    private fun why(block: () -> Unit): Why = assertThrows(EmergencyException::class.java) { block() }.why
    private fun EmergencyReader.content(name: String) = bytes(list.items.first { it.name == name })
    private fun assertAll(r: EmergencyReader, all: Map<String, ByteArray> = things) { assertEquals(all.keys, r.list.items.mapTo(LinkedHashSet()) { it.name }); all.forEach { (n, b) -> assertArrayEquals(n, b, r.content(n)) } }

    @Test fun whatWentInComesOutTheSame() {
        val folder = temp.newFolder("drive")
        val made = make(FolderShelf(folder))
        assertTrue(made.whole); assertEquals(0, made.missed)
        assertTrue("several pieces", made.pieces.size >= 5)
        assertEquals(setOf("READ ME.txt", "list.qefto", "list-copy.qefto") + made.pieces.map { "qefto-${it.n}.qefto" }, folder.list()!!.toSet())
        val r = open(FolderShelf(folder))
        assertEquals("Galaxy A54", r.list.card.label); assertEquals(5_000, r.list.at)
        assertTrue(r.look().whole); runBlocking { r.check() }.let { assertTrue(it.whole); assertTrue(it.all); assertTrue(it.lost.isEmpty()) }
        assertAll(r)
        // Only what's longer than a piece is cut.
        assertEquals(listOf("DCIM/Camera/VID_1.mp4"), r.list.items.filter { it.extents.size > 1 }.map { it.name })
    }

    @Test fun noPieceIsTooLongForAnyDrive() {
        assertTrue(CloudCrypto.encryptedSize(EmergencyFile.ROOM) < 2_000_000_000L)
        val folder = temp.newFolder(); make(FolderShelf(folder))
        folder.listFiles()!!.filter { it.name.startsWith("qefto-") }.forEach { assertTrue(it.length() <= CloudCrypto.encryptedSize(room)) }
    }

    @Test fun nothingInTheFolderSaysWhoseItIs() {
        val folder = temp.newFolder(); make(FolderShelf(folder))
        val words = listOf("Galaxy", "0123456789abcdef", "IMG_1", "letter.pdf", "DCIM", "contacts")
        folder.listFiles()!!.forEach { f -> val text = f.readBytes().toString(Charsets.ISO_8859_1); words.forEach { assertFalse("${f.name} says $it", it in text) } }
    }

    // ---- The lock ------------------------------------------------------------------------------------------------------------

    @Test fun aWrongPassphraseIsAWrongPassphrase() {
        val folder = temp.newFolder(); make(FolderShelf(folder))
        assertThrows(CloudLockedException::class.java) { open(FolderShelf(folder), "another sentence") }
        assertThrows("its own passphrase has no recovery key", CloudLockedException::class.java) { EmergencyFile.find(FolderShelf(folder)).lock.openWithRecovery(ByteArray(16)) }
        assertFalse(EmergencyFile.find(FolderShelf(folder)).lock.cloud)
    }

    /** Made without the passphrase, from the cloud's key; opened anywhere with the passphrase or the recovery key. */
    @Test fun theCloudsPassphraseAndRecoveryKeyOpenIt() {
        val cloud = Keychain.create("my cloud sentence".toCharArray(), quick)
        val folder = temp.newFolder()
        runBlocking { writer(FolderShelf(folder), lock = EmergencyFile.cloudLock(cloud.keychain, cloud.masterKey, key)).write(sources()) }
        assertAll(open(FolderShelf(folder), "my cloud sentence"))
        val found = EmergencyFile.find(FolderShelf(folder))
        assertTrue(found.lock.cloud)
        assertArrayEquals(key, found.lock.openWithRecovery(RecoveryKey.parse(RecoveryKey.format(cloud.recovery))!!))
        assertThrows(CloudLockedException::class.java) { found.lock.open("a long sentence".toCharArray()) }
        // The cloud's passphrase was changed since: this file keeps the one it was made with.
        cloud.keychain.withPassphrase(cloud.masterKey, "a newer one".toCharArray())
        assertThrows(CloudLockedException::class.java) { found.lock.open("a newer one".toCharArray()) }
        assertFalse("the cloud's own key isn't in it", CloudCrypto.b64(cloud.masterKey) in found.lock.text)
    }

    // ---- Damage ----------------------------------------------------------------------------------------------------------------

    private fun flip(file: File, at: Long) = RandomAccessFile(file, "rw").use { f -> f.seek(at); val b = f.read(); f.seek(at); f.write(b xor 1) }

    @Test fun aChangedByteCostsOnlyWhatLiesThere() {
        val folder = temp.newFolder(); make(FolderShelf(folder))
        val r = open(FolderShelf(folder))
        val photo = r.list.items.first { it.name == "DCIM/Camera/IMG_12.jpg" }
        val n = photo.extents[0].piece; val segment = photo.extents[0].at / mb
        flip(File(folder, "qefto-$n.qefto"), CloudCrypto.HEADER_BYTES + segment * (mb + CloudCrypto.TAG_BYTES) + 77)
        val health = runBlocking { r.check() }
        assertEquals(listOf(n), health.hurt); assertTrue(health.missing.isEmpty())
        val lost = health.lost.map { r.list.items[it].name }
        assertTrue("IMG_12 or its neighbours in that megabyte", lost.isNotEmpty() && lost.size <= 5)
        r.list.items.forEach { i -> if (i.name in lost) assertThrows(CloudDamagedException::class.java) { r.bytes(i) } else assertArrayEquals(things[i.name], r.bytes(i)) }
    }

    @Test fun aChangedBeginningIsSaidAndLosesNothing() {
        val folder = temp.newFolder(); make(FolderShelf(folder)); flip(File(folder, "qefto-2.qefto"), 1)
        val r = open(FolderShelf(folder)); val health = runBlocking { r.check() }
        assertEquals(listOf(2), health.hurt); assertTrue(health.lost.isEmpty()); assertAll(r)
    }

    @Test fun aMissingPieceIsNamedAtOnceAndTheRestComesBack() {
        val folder = temp.newFolder(); make(FolderShelf(folder)); assertTrue(File(folder, "qefto-2.qefto").delete())
        val r = open(FolderShelf(folder))
        for (health in listOf(r.look(), runBlocking { r.check() })) {
            assertEquals(listOf(2), health.missing); assertTrue(health.lost.isNotEmpty())
            r.list.items.forEachIndexed { i, item -> if (i in health.lost) assertThrows(CloudDamagedException::class.java) { r.bytes(item) } else assertArrayEquals(things[item.name], r.bytes(item)) }
        }
    }

    @Test fun aPieceCutShortIsHurt() {
        val folder = temp.newFolder(); make(FolderShelf(folder))
        RandomAccessFile(File(folder, "qefto-1.qefto"), "rw").use { it.setLength(it.length() - 5) }
        val r = open(FolderShelf(folder))
        assertEquals(listOf(1), r.look().hurt); assertEquals(listOf(1), runBlocking { r.check() }.hurt)
        assertArrayEquals("what lies before it is whole", things["contacts"], r.content("contacts"))
    }

    @Test fun aPieceOfAnotherFileIsNotTaken() {
        val a = temp.newFolder(); val b = temp.newFolder(); make(FolderShelf(a)); make(FolderShelf(b))
        File(b, "qefto-1.qefto").copyTo(File(a, "qefto-1.qefto"), overwrite = true)
        val health = runBlocking { open(FolderShelf(a)).check() }
        assertEquals(listOf(1), health.hurt); assertTrue(health.lost.isNotEmpty())
    }

    @Test fun oneOfTheTwoListsIsEnough() {
        for (broken in listOf("list.qefto", "list-copy.qefto")) {
            val folder = temp.newFolder(); make(FolderShelf(folder))
            flip(File(folder, broken), File(folder, broken).length() - 9); assertAll(open(FolderShelf(folder)))
            File(folder, broken).delete(); assertAll(open(FolderShelf(folder)))
        }
        val folder = temp.newFolder(); make(FolderShelf(folder))
        // The place where the lock is: still not taken for a wrong passphrase.
        listOf("list.qefto", "list-copy.qefto").forEach { flip(File(folder, it), 40) }
        assertEquals(Why.Damaged, why { open(FolderShelf(folder)) })
        assertEquals(Why.NotOne, why { open(FolderShelf(temp.newFolder())) })
        assertEquals(Why.Gone, why { open(FolderShelf(File(temp.root, "not there"))) })
    }

    @Test fun oneMadeByANewerQeftoSaysSo() {
        val folder = temp.newFolder()
        val newer = EmergencyFile.Lock(own.text.replace("\"v\":1", "\"v\":2"))
        runBlocking { writer(FolderShelf(folder), lock = newer).write(sources()) }
        assertEquals(Why.Newer, why { open(FolderShelf(folder)) })
    }

    // ---- Making it, when things go wrong -------------------------------------------------------------------------------------------

    /** A drive that's pulled out after [writes] writes, is full after [full] bytes, or gives back something else. */
    private class Shaky(folder: File, var writes: Int = Int.MAX_VALUE, var full: Long = Long.MAX_VALUE, var liar: Int = 0) : Shelf {
        private val real = FolderShelf(folder)
        private var out = false
        private fun there() { if (out) throw IOException("EIO") }
        override fun names(): List<String> { there(); return real.names() }
        override fun open(name: String): Bytes? { there(); return real.open(name)?.let { b -> if (liar <= 0 || !name.startsWith("qefto-")) b else { liar--; object : Bytes by b { override fun read(at: Long, into: ByteArray, off: Int, len: Int) = b.read(at, into, off, len).also { if (at == 0L) into[off] = 9 } } } } }
        override fun delete(name: String) { there(); real.delete(name) }
        override fun free() = -1L
        override fun create(name: String): Sink { there(); val to = real.create(name); return object : Sink() {
            override fun write(b: ByteArray, off: Int, len: Int) { if (writes-- <= 0) out = true; there(); full -= len; if (full < 0) throw IOException("write failed: ENOSPC (No space left on device)"); to.write(b, off, len) }
            override fun sync() { there(); to.sync() }
            override fun close() = to.close()
        } }
    }

    /** Pulled out at every single write: what was done is readable, and going on finishes it without writing that again. */
    @Test fun aDrivePulledOutKeepsWhatWasDone() {
        val total = Shaky(temp.newFolder()).let { s -> make(s); Int.MAX_VALUE - s.writes }
        assertTrue(total > 20)
        for (n in 0 until total step 2) {
            val folder = temp.newFolder()
            assertEquals("at write $n", Why.Gone, why { make(Shaky(folder, writes = n)) })
            val before = try { open(FolderShelf(folder)) } catch (e: EmergencyException) { null }
            before?.let { r -> assertFalse("never called whole", r.list.whole && n < total - 2); r.list.items.forEach { assertArrayEquals(things[it.name], r.bytes(it)) } }
            // A piece with nothing whole in it is made anew; all the others stay as they were.
            val used = before?.list?.items.orEmpty().flatMap { i -> i.extents.map { it.piece } }.toSet()
            val kept = before?.list?.pieces.orEmpty().filter { it.n in used }.associate { it.n to File(folder, "qefto-${it.n}.qefto").lastModified() }
            val w = writer(FolderShelf(folder), before?.list)
            assertEquals(things.size - (before?.list?.items?.size ?: 0), w.left(sources()).size)
            assertTrue(runBlocking { w.write(sources()) }.whole)
            kept.forEach { (k, at) -> assertEquals(at, File(folder, "qefto-$k.qefto").lastModified()) }
            val r = open(FolderShelf(folder)); assertAll(r); assertTrue(r.look().whole)
            assertEquals("nothing left lying about", r.list.pieces.size + 3, folder.list()!!.size)
        }
    }

    /** There are drives that don't shorten a file that's written over: the list must not keep the end of an older, longer one. */
    @Test fun nothingIsWrittenOver() {
        val folder = temp.newFolder()
        File(folder, "list.qefto").writeBytes(bytes(900_000)); File(folder, "list-copy.qefto").writeBytes(bytes(900_000))
        val stubborn = object : Shelf by FolderShelf(folder) {
            override fun create(name: String): Sink { val f = File(folder, name); val before = f.length(); return FolderShelf(folder).create(name).also { assertEquals("$name was ${before} bytes", 0L, f.length()); assertTrue(f.exists()) } }
        }
        assertTrue(make(stubborn).whole); assertAll(open(FolderShelf(folder)))
    }

    @Test fun aFullDriveSaysSoAndSpaceIsCountedFirst() {
        assertEquals(Why.Full, why { make(Shaky(temp.newFolder(), full = 4L * mb)) })
        val small = object : Shelf by FolderShelf(temp.newFolder()) { override fun free() = 5L * mb; override fun create(name: String): Sink = error("nothing may be written") }
        assertEquals(Why.Full, why { make(small) })
        assertTrue(writer(small).needs(sources()) > things.values.sumOf { it.size })
    }

    @Test fun whatComesBackDifferentIsWrittenOnceMore() {
        val folder = temp.newFolder()
        assertTrue(make(Shaky(folder, liar = 1)).whole); assertAll(open(FolderShelf(folder)))
        assertEquals("a drive that lies twice isn't trusted", Why.Untrue, why { make(Shaky(temp.newFolder(), liar = 99)) })
    }

    @Test fun whatCantBeReadIsCountedAndTheRestGoesIn() {
        val broken = object : InputStream() { private var n = 0; override fun read(): Int = error(""); override fun read(b: ByteArray, off: Int, len: Int): Int { if (n++ > 2) throw IOException("EIO"); return minOf(len, 1000) } }
        val some = sources() + Source(EmergencyFile.FILE, "gone.jpg", 500, 1) { throw java.io.FileNotFoundException() } + Source(EmergencyFile.FILE, "half.jpg", 9_000, 1) { broken } + source("after.jpg", bytes(77))
        val folder = temp.newFolder()
        val made = runBlocking { writer(FolderShelf(folder)).write(some) }
        assertEquals(2, made.missed); assertTrue(made.whole)
        assertAll(open(FolderShelf(folder)), things + ("after.jpg" to bytes(77)))
        assertEquals(Why.Empty, why { runBlocking { writer(FolderShelf(temp.newFolder())).write(listOf(Source(EmergencyFile.FILE, "gone", 5, 1) { throw IOException() })) } })
    }

    /** Files that grow or shrink between being counted and being read. */
    @Test fun aFileThatChangesMeanwhileIsWhole() {
        val grown = bytes(5 * mb); val shrunk = bytes(10)
        val folder = temp.newFolder()
        runBlocking { writer(FolderShelf(folder)).write(listOf(Source(EmergencyFile.FILE, "grown", 100, 1) { grown.inputStream() }, Source(EmergencyFile.FILE, "shrunk", 4L * mb, 1) { shrunk.inputStream() }, source("last", bytes(99)))) }
        assertAll(open(FolderShelf(folder)), mapOf("grown" to grown, "shrunk" to shrunk, "last" to bytes(99)))
    }

    @Test fun progressOnlyGoesUpAndReadsBack() {
        val steps = ArrayList<Triple<Boolean, Long, Long>>()
        runBlocking { writer(FolderShelf(temp.newFolder())).write(sources()) { steps += Triple(it.reading, it.done, it.of) } }
        val (reading, writing) = steps.partition { it.first }
        for (some in listOf(writing, reading)) { assertTrue(some.zipWithNext().all { (a, b) -> a.second <= b.second }); assertTrue(some.all { it.second <= it.third }) }
        assertEquals(reading.last().second, reading.last().third); assertTrue(steps.indexOfFirst { it.first } > steps.indexOfLast { !it.first })
    }

    // ---- As one .zip -----------------------------------------------------------------------------------------------------------------

    @Test fun asOneZipItOpensAnywhere() {
        val zip = File(temp.root, "out/phone.zip")
        val shelf = ZipShelf(zip, "Qefto emergency 2026-12-30")
        assertTrue(make(shelf).whole)
        val r = open(ZipReading(ChannelBytes(FileInputStream(zip).channel)))
        assertTrue(runBlocking { r.check() }.whole); assertAll(r)
        // Java's own reader, as a computer's: sums and sizes are right, and it unpacks to the folder.
        val folder = temp.newFolder()
        ZipFile(zip).use { z -> z.entries().asSequence().forEach { e -> assertEquals(ZipEntry.STORED, e.method); assertTrue(e.name.startsWith("Qefto emergency 2026-12-30/")); z.getInputStream(e).use { from -> File(folder, e.name.substringAfter('/')).outputStream().use { from.copyTo(it) } } } }
        assertAll(open(FolderShelf(folder)))
        // Packed anew on a computer: squeezed has to be unpacked first, and that's what's said.
        val again = File(temp.root, "again.zip")
        ZipOutputStream(again.outputStream()).use { z -> folder.listFiles()!!.forEach { z.putNextEntry(ZipEntry(it.name)); z.write(it.readBytes()); z.closeEntry() } }
        assertEquals(Why.Squeezed, why { open(ZipReading(ChannelBytes(FileInputStream(again).channel))) })
        val no = File(temp.root, "no.zip").apply { writeBytes(bytes(5000)) }
        assertEquals(Why.NotOne, why { open(ZipReading(ChannelBytes(FileInputStream(no).channel))) })
    }
}
