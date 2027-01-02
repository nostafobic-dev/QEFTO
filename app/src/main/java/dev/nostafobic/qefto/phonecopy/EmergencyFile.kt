package dev.nostafobic.qefto.phonecopy

import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudDamagedException
import dev.nostafobic.qefto.cloud.CloudLockedException
import dev.nostafobic.qefto.cloud.Keychain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.coroutineContext

/*
 * 3.0.0 (docs/v3/07-emergency-file.md): a copy of the phone in a folder somebody can hold in their hand, for when Telegram is
 * slow or there's no internet. Nothing here needs Android or the internet, so all of it can be tested.
 *
 * In the folder: "READ ME.txt", the contents in pieces of at most 2 GB ("qefto-1.qefto"…: a FAT32 drive takes no file over
 * 4 GB), and the list of what's in them, twice, so that one bad spot on a drive can't take everything. The pieces are encrypted
 * as the cloud's files are ([CloudCrypto.encrypt]), each with a key of its own, and those keys are in the list. The list is
 * sealed with the file's key, and the file's key is locked with a passphrase ([Lock]).
 */

/** Where an emergency file lies: a folder, or one .zip. Everything throws [IOException] when the drive isn't there any more. */
internal interface Shelf {
    fun names(): List<String>
    /** Null where there's no such file. */
    fun open(name: String): Bytes?
    fun create(name: String): Sink
    fun delete(name: String)
    /** Free bytes, or -1 where nobody says. */
    fun free(): Long
    /** What's written can't be written again: a .zip only grows. */
    val once: Boolean get() = false
    /** Everything is in. */
    fun finish() {}
    /** Nobody reads it any more. */
    fun close() {}
}

/** A file that can be read anywhere in it. */
internal interface Bytes : Closeable {
    val size: Long
    /** As [InputStream.read]: how many came, -1 at the end. */
    fun read(at: Long, into: ByteArray, off: Int, len: Int): Int

    /** Fills [into] from [at]; how many came. */
    fun fill(at: Long, into: ByteArray): Int {
        var n = 0
        while (n < into.size) { val r = read(at + n, into, n, into.size - n); if (r <= 0) break; n += r }
        return n
    }
}

/** A file being written. [sync]: what's written is on the drive, not only on its way there. */
internal abstract class Sink : OutputStream() {
    abstract fun sync()
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
}

/** What went wrong with the file as a whole. A wrong passphrase is a [CloudLockedException]. */
internal class EmergencyException(val why: Why, cause: Throwable? = null) : Exception(why.name, cause) {
    enum class Why {
        /** No emergency file is there. */ NotOne,
        /** Made by a newer Qefto. */ Newer,
        /** Neither of its two lists can be read. */ Damaged,
        /** The drive was taken out. */ Gone,
        /** There's no room left on it. */ Full,
        /** It gives back something else than what was written. */ Untrue,
        /** The .zip was made anew and squeezed: it has to be unpacked first. */ Squeezed,
        /** It was stopped before its first piece was done, or nothing could be read. */ Empty
    }
}

/** Something to put in. [open] is called once. [mark]: what the one who reads it has to know besides the name. */
internal class Source(val kind: String, val name: String, val size: Long, val modified: Long, val count: Int = 1, val mark: String = "", val open: () -> InputStream) {
    /** Two sources with the same key are the same thing, so one that's in already isn't written again. */
    val key: String get() = if (kind == EmergencyFile.FILE || kind == EmergencyFile.APP) "$kind|$name|$size|$modified|$mark" else kind
}

internal object EmergencyFile {
    const val FORMAT = 1
    const val LIST = "list.qefto"
    const val COPY = "list-copy.qefto"
    const val README = "READ ME.txt"
    /** The folder's name begins with it; the day follows. */
    const val FOLDER = "Qefto emergency"
    /** How much goes into one piece: with what encrypting adds it stays under 2 GB. */
    const val ROOM = 1900L * CloudCrypto.SEGMENT
    private const val MAGIC = "QEFTOEF1"
    private const val LIST_PURPOSE = "qefto-emergency-list-v1"
    private const val KEY_PURPOSE = "qefto-emergency-key-v1"
    /** No list is longer; a damaged length must not ask for all of the phone's memory. */
    private const val LONGEST = 256L shl 20

    /** [Item.kind]: the contacts, the calls and the list of apps are as the cloud has them; an app's install file; a file of the phone. */
    const val CONTACTS = "contacts"; const val CALLS = "calls"; const val APPS = "apps"; const val APP = "app"; const val FILE = "file"

    fun piece(n: Int) = "qefto-$n.qefto"

    // ---- The lock ------------------------------------------------------------------------------------------------------------

    /**
     * How the file's key is locked: with the cloud's passphrase ([cloud]: the file carries the cloud's own locked key, so the
     * passphrase or the recovery key opens it anywhere, without the internet), or with a passphrase of its own, which has no
     * recovery key. Anyone who finds the drive can read this much, and it says nothing about the phone or its owner.
     */
    class Lock(private val json: JSONObject) {
        constructor(text: String) : this(JSONObject(text))
        val cloud: Boolean get() = json.getString("lock") == "cloud"
        val text: String get() = json.toString()

        fun open(passphrase: CharArray): ByteArray {
            if (cloud) { val master = Keychain.read(json.getString("keychain")).unlock(passphrase); return try { withMaster(master) } finally { master.fill(0) } }
            val kek = CloudCrypto.deriveKey(passphrase, CloudCrypto.Kdf.read(json.getJSONObject("kdf")))
            return try { CloudCrypto.open(kek, CloudCrypto.unb64(json.getString("key")), KEY_PURPOSE) } finally { kek.fill(0) }
        }

        /** [secret]: what [dev.nostafobic.qefto.cloud.RecoveryKey.parse] read. */
        fun openWithRecovery(secret: ByteArray): ByteArray {
            if (!cloud) throw CloudLockedException("No recovery key.")
            val master = Keychain.read(json.getString("keychain")).unlockWithRecovery(secret)
            return try { withMaster(master) } finally { master.fill(0) }
        }

        private fun withMaster(master: ByteArray) = CloudCrypto.open(CloudCrypto.hkdf(master, KEY_PURPOSE), CloudCrypto.unb64(json.getString("key")), KEY_PURPOSE)
    }

    fun cloudLock(keychain: Keychain, master: ByteArray, key: ByteArray): Lock = Lock(JSONObject().put("v", FORMAT).put("lock", "cloud").put("keychain", keychain.json())
        .put("key", CloudCrypto.b64(CloudCrypto.seal(CloudCrypto.hkdf(master, KEY_PURPOSE), key, KEY_PURPOSE))))

    fun ownLock(passphrase: CharArray, key: ByteArray, kdf: CloudCrypto.Kdf = CloudCrypto.Kdf()): Lock {
        val kek = CloudCrypto.deriveKey(passphrase, kdf)
        return try { Lock(JSONObject().put("v", FORMAT).put("lock", "own").put("kdf", kdf.json()).put("key", CloudCrypto.b64(CloudCrypto.seal(kek, key, KEY_PURPOSE)))) } finally { kek.fill(0) }
    }

    // ---- The list --------------------------------------------------------------------------------------------------------------

    /** [length] bytes of a piece, from [at] in its plain content. */
    class Extent(val piece: Int, val at: Long, val length: Long)

    class Item(val kind: String, val name: String, val size: Long, val modified: Long, val count: Int, val mark: String, val extents: List<Extent>) {
        val key: String get() = Source(kind, name, size, modified, count, mark) { throw IOException() }.key
    }

    /** One piece: its key, its size as it lies on the drive, how much is in it, and its hash. */
    class Piece(val n: Int, val key: ByteArray, val prefix: ByteArray, val size: Long, val plain: Long, val sha: String)

    /**
     * What's in the file. [turn] goes up each time it's written. [whole]: it was finished and read back; one that was stopped
     * still gives back what's in it. [missed]: how many files couldn't be read on the phone.
     */
    class Listing(val id: String, val at: Long, val turn: Int, val card: PhoneCard, val everything: Boolean, val whole: Boolean, val missed: Int, val pieces: List<Piece>, val items: List<Item>) {
        val bytes: Long get() = pieces.sumOf { it.size }

        /** One line for each thing, so that a hundred thousand photos needn't be one text in memory. */
        fun pack(): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).bufferedWriter().use { w ->
            w.append(JSONObject().put("v", FORMAT).put("id", id).put("at", at).put("turn", turn).put("card", card.json()).put("everything", everything).put("whole", whole).put("missed", missed).toString()).append('\n')
            pieces.forEach { p -> w.append(JSONArray(listOf("p", p.n, CloudCrypto.b64(p.key), CloudCrypto.b64(p.prefix), p.size, p.plain, p.sha)).toString()).append('\n') }
            items.forEach { i -> w.append(JSONArray(listOf<Any>("i", i.kind, i.name, i.size, i.modified, i.count, i.mark) + i.extents.flatMap { listOf<Any>(it.piece, it.at, it.length) }).toString()).append('\n') }
        } }.toByteArray()

        companion object {
            fun read(bytes: ByteArray): Listing = GZIPInputStream(ByteArrayInputStream(bytes)).bufferedReader().useLines { lines ->
                val all = lines.iterator()
                val head = JSONObject(all.next())
                if (head.getInt("v") > FORMAT) throw EmergencyException(EmergencyException.Why.Newer)
                val pieces = ArrayList<Piece>(); val items = ArrayList<Item>()
                while (all.hasNext()) JSONArray(all.next()).let { a -> when (a.getString(0)) {
                    "p" -> pieces += Piece(a.getInt(1), CloudCrypto.unb64(a.getString(2)), CloudCrypto.unb64(a.getString(3)), a.getLong(4), a.getLong(5), a.getString(6))
                    "i" -> items += Item(a.getString(1), a.getString(2), a.getLong(3), a.getLong(4), a.getInt(5), a.getString(6), (7 until a.length() step 3).map { Extent(a.getInt(it), a.getLong(it + 1), a.getLong(it + 2)) })
                } }
                Listing(head.getString("id"), head.getLong("at"), head.getInt("turn"), PhoneCard.read(head.getJSONObject("card").toString()), head.optBoolean("everything"), head.optBoolean("whole"), head.optInt("missed"), pieces, items)
            }
        }
    }

    /** The list as it lies on the drive: eight letters, the lock and its hash, then the list sealed with [key]. */
    fun seal(list: Listing, lock: Lock, key: ByteArray): ByteArray {
        val head = lock.text.toByteArray()
        return MAGIC.toByteArray() + ByteBuffer.allocate(4).putInt(head.size).array() + head + CloudCrypto.sha256().digest(head) + CloudCrypto.seal(CloudCrypto.hkdf(key, LIST_PURPOSE), list.pack(), LIST_PURPOSE + hex(CloudCrypto.sha256().digest(head)))
    }

    /** An emergency file that was found, before anyone has typed a passphrase. */
    class Found(val shelf: Shelf, internal val lists: List<Sealed>) {
        val lock: Lock get() = lists[0].lock
    }
    internal class Sealed(val lock: Lock, val head: ByteArray, val body: ByteArray, val sha: String)

    /** Looks for one on [shelf]. Throws [EmergencyException]. */
    fun find(shelf: Shelf): Found {
        var seen = false
        val lists = listOf(LIST, COPY).mapNotNull { name ->
            val bytes = try { shelf.open(name) } catch (e: IOException) { null } ?: return@mapNotNull null
            seen = true
            try { bytes.use { b -> if (b.size > LONGEST) null else unwrap(ByteArray(b.size.toInt()).also { if (b.fill(0, it) < it.size) return@mapNotNull null }) } }
            catch (e: EmergencyException) { throw e } catch (e: Exception) { null }
        }
        if (!seen) throw EmergencyException(if (runCatching { shelf.names() }.isFailure) EmergencyException.Why.Gone else EmergencyException.Why.NotOne)
        if (lists.isEmpty()) throw EmergencyException(EmergencyException.Why.Damaged)
        return Found(shelf, lists)
    }

    private fun unwrap(all: ByteArray): Sealed? {
        val start = MAGIC.length + 4
        if (all.size < start || String(all, 0, MAGIC.length, Charsets.US_ASCII) != MAGIC) return null
        val n = ByteBuffer.wrap(all, MAGIC.length, 4).int
        if (n !in 1..(1 shl 20) || all.size < start + n + 32) return null
        val head = all.copyOfRange(start, start + n)
        // Told apart from a wrong passphrase, or a worn-out drive would have people doubt their memory.
        if (!CloudCrypto.sha256().digest(head).contentEquals(all.copyOfRange(start + n, start + n + 32))) return null
        val json = JSONObject(String(head))
        if (json.getInt("v") > FORMAT) throw EmergencyException(EmergencyException.Why.Newer)
        return Sealed(Lock(json), head, all.copyOfRange(start + n + 32, all.size), hex(CloudCrypto.sha256().digest(all)))
    }

    /** Opens it with the file's [key] (from [Lock.open]): of its two lists the newer one that's whole. */
    fun open(found: Found, key: ByteArray): EmergencyReader {
        val lists = found.lists.mapNotNull { s ->
            try { Listing.read(CloudCrypto.open(CloudCrypto.hkdf(key, LIST_PURPOSE), s.body, LIST_PURPOSE + hex(CloudCrypto.sha256().digest(s.head)))) to s.sha }
            catch (e: EmergencyException) { throw e } catch (e: Exception) { null }
        }
        val (list, sha) = lists.maxByOrNull { it.first.turn } ?: throw EmergencyException(EmergencyException.Why.Damaged)
        return EmergencyReader(found.shelf, list, sha)
    }

    internal fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    internal fun gone(shelf: Shelf): Boolean = runCatching { shelf.names().none { it == LIST || it == COPY || it == README } }.getOrDefault(true)
}

/** How a file came through its check. [missing] and [hurt]: numbers of pieces; [lost]: what can't come back, by its place in the list. */
internal class Health(val missing: List<Int>, val hurt: List<Int>, val lost: Set<Int>, /** Every byte was read, not only names and sizes. */ val all: Boolean) {
    val whole: Boolean get() = missing.isEmpty() && hurt.isEmpty()
}

/**
 * Writes an emergency file. What's done stays done: after every piece the list is written anew, so a drive that's pulled out
 * keeps all the pieces before, and [before] (that list, read back) goes on after them. At the end every piece is read back and
 * compared; only then is the file called [EmergencyFile.Listing.whole].
 */
internal class EmergencyWriter(private val shelf: Shelf, private val key: ByteArray, private val lock: EmergencyFile.Lock, private val card: PhoneCard, private val everything: Boolean, private val at: Long,
    private val readme: String, private val id: String = SwitchBook.newId(), before: EmergencyFile.Listing? = null, private val room: Long = EmergencyFile.ROOM) {

    /** How far it is: [done] of [of] bytes, writing or [reading] back. */
    class Step(val reading: Boolean, val done: Long, val of: Long)

    private val pieces = ArrayList<EmergencyFile.Piece>()
    private val items = ArrayList<EmergencyFile.Item>()
    private var turn = before?.turn ?: 0
    private var missed = 0
    /** The finished list's hash, for the note in the cloud. */
    var sha = ""
        private set

    init {
        if (before != null) {
            val there = guarded { before.pieces.filter { p -> shelf.open(EmergencyFile.piece(p.n))?.use { it.size == p.size } == true }.mapTo(HashSet()) { it.n } }
            items += before.items.filter { i -> i.extents.all { it.piece in there } }
            // A piece nothing whole is in any more only takes room.
            val used = items.flatMapTo(HashSet()) { i -> i.extents.map { it.piece } }
            pieces += before.pieces.filter { it.n in there && it.n in used }
        }
    }

    /** What's still to be written of [sources]. */
    fun left(sources: List<Source>): List<Source> { val have = items.mapTo(HashSet()) { it.key }; return sources.filter { it.key !in have } }

    /** What [sources] take on the drive, encrypted. */
    fun needs(sources: List<Source>): Long = left(sources).sumOf { it.size + it.size / 60_000 + 200 } + 1_000_000

    suspend fun write(sources: List<Source>, told: (Step) -> Unit = {}): EmergencyFile.Listing {
        val job = coroutineContext
        var left = left(sources)
        if (shelf.free().let { it >= 0 && it < needs(left) }) throw EmergencyException(EmergencyException.Why.Full)
        put(EmergencyFile.README, readme.toByteArray())
        // What a stop left behind: pieces no list knows.
        if (!shelf.once) runCatching { shelf.names() }.getOrDefault(emptyList()).filter { n -> n.startsWith("qefto-") && n.endsWith(".qefto") && pieces.none { EmergencyFile.piece(it.n) == n } }.forEach { runCatching { shelf.delete(it) } }
        var again = false
        while (true) {
            val of = left.sumOf { it.size }
            val feed = Feed(left) { done -> job.ensureActive(); told(Step(false, done, maxOf(of, done))) }
            try { while (feed.more) piece(feed) } finally { feed.close() }
            missed += feed.missed
            if (items.isEmpty()) throw EmergencyException(EmergencyException.Why.Empty)
            val bad = readBack { done, all -> job.ensureActive(); told(Step(true, done, all)) }
            if (bad.isEmpty()) break
            // Once more: a loose plug is more likely than a broken drive. Twice is the drive.
            if (again || shelf.once) throw EmergencyException(EmergencyException.Why.Untrue)
            again = true
            bad.forEach { n -> pieces.removeAll { it.n == n }; runCatching { shelf.delete(EmergencyFile.piece(n)) } }
            items.removeAll { i -> i.extents.any { it.piece in bad } }
            left = left(sources)
        }
        return save(whole = true).also { guarded { shelf.finish() } }
    }

    private fun piece(feed: Feed) {
        // The lowest free number, so that none is ever missing between them.
        val n = generateSequence(1) { it + 1 }.first { k -> pieces.none { it.n == k } }
        val own = CloudCrypto.randomKey(); val prefix = CloudCrypto.randomBytes(7)
        val digest = CloudCrypto.sha256()
        feed.begin(n)
        val name = EmergencyFile.piece(n)
        var done = false
        val size = try {
            guarded { shelf.create(name) }.let { sink -> try { CloudCrypto.encrypt(own, feed, Guarded(sink, digest), prefix = prefix).also { guarded { sink.sync() }; done = true } } finally { runCatching { sink.close() } } }
        } finally { if (!done) runCatching { if (!shelf.once) shelf.delete(name) } }
        if (feed.plain == 0L) { if (!shelf.once) runCatching { shelf.delete(name) }; return }
        pieces += EmergencyFile.Piece(n, own, prefix, size, feed.plain, EmergencyFile.hex(digest.digest()))
        items += feed.take()
        if (!shelf.once) save(whole = false)
    }

    /** Writes the list twice, the copy first: whenever the drive goes, one of the two is whole. */
    private fun save(whole: Boolean): EmergencyFile.Listing {
        val list = EmergencyFile.Listing(id, at, ++turn, card, everything, whole, missed, pieces.toList(), items.toList())
        val bytes = EmergencyFile.seal(list, lock, key)
        put(EmergencyFile.COPY, bytes); put(EmergencyFile.LIST, bytes)
        if (whole) for (name in listOf(EmergencyFile.COPY, EmergencyFile.LIST)) {
            val back = guarded { shelf.open(name)?.use { b -> ByteArray(b.size.toInt().coerceAtMost(bytes.size + 1)).also { b.fill(0, it) } } }
            if (back == null || !back.contentEquals(bytes)) throw EmergencyException(EmergencyException.Why.Untrue)
        }
        sha = EmergencyFile.hex(CloudCrypto.sha256().digest(bytes))
        return list
    }

    private fun put(name: String, bytes: ByteArray) = guarded { shelf.create(name).use { it.write(bytes, 0, bytes.size); it.sync() } }

    /** Every piece against what was written. Returns those that don't match. */
    private fun readBack(told: (Long, Long) -> Unit): List<Int> {
        val of = pieces.sumOf { it.size }
        var done = 0L
        val buffer = ByteArray(1 shl 20)
        return pieces.filter { p ->
            val digest = CloudCrypto.sha256()
            var n = 0L
            val bytes = guarded { shelf.open(EmergencyFile.piece(p.n)) }
            try { bytes?.use { b -> while (true) { val r = b.read(n, buffer, 0, buffer.size); if (r <= 0) break; digest.update(buffer, 0, r); n += r; told(done + n, of) } } }
            catch (e: IOException) { if (EmergencyFile.gone(shelf)) throw EmergencyException(EmergencyException.Why.Gone) }
            done += p.size
            n != p.size || EmergencyFile.hex(digest.digest()) != p.sha
        }.map { it.n }
    }

    /** What the drive says, as what it means. */
    private fun <T> guarded(block: () -> T): T = try { block() } catch (e: CancellationException) { throw e } catch (e: EmergencyException) { throw e } catch (e: Exception) {
        if (e !is IOException && e !is SecurityException && e !is IllegalArgumentException && e !is IllegalStateException) throw e
        val words = generateSequence<Throwable>(e) { it.cause }.take(5).joinToString { it.message.orEmpty() }
        throw EmergencyException(if ("ENOSPC" in words || "No space" in words) EmergencyException.Why.Full else if ("EFBIG" in words) EmergencyException.Why.Full else EmergencyException.Why.Gone, e)
    }

    private inner class Guarded(private val to: OutputStream, private val digest: MessageDigest) : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) { guarded { to.write(b, off, len) }; digest.update(b, off, len) }
    }

    /**
     * The sources one after another, as the content of one piece after another. One that fits into the next piece isn't cut, so
     * that a broken piece costs only what's in it. One that can't be read is left out and counted; the rest goes on.
     */
    private inner class Feed(sources: List<Source>, private val told: (Long) -> Unit) : InputStream() {
        private inner class One(val source: Source, val stream: InputStream) { val extents = ArrayList<EmergencyFile.Extent>(); var size = 0L }
        private val waiting = ArrayDeque(sources)
        private var now: One? = null
        private val finished = ArrayList<EmergencyFile.Item>()
        private var n = 0
        private var ended = false
        private var done = 0L
        var plain = 0L
            private set
        var missed = 0
            private set
        val more: Boolean get() = now != null || waiting.isNotEmpty()

        fun begin(piece: Int) { n = piece; plain = 0; ended = false }
        /** What's whole by now. */
        fun take(): List<EmergencyFile.Item> = finished.toList().also { finished.clear() }

        private fun next(): One? {
            while (true) {
                val s = waiting.firstOrNull() ?: return null
                if (plain > 0 && s.size > room - plain && s.size <= room) return null
                waiting.removeFirst()
                try { return One(s, s.open()).also { now = it } } catch (e: CancellationException) { throw e } catch (e: Exception) { missed++ }
            }
        }

        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (!ended) {
                if (plain >= room) break
                val one = now ?: next() ?: break
                told(done)
                val r = try { one.stream.read(b, off, minOf(len.toLong(), room - plain).toInt()) } catch (e: CancellationException) { throw e } catch (e: Exception) { missed++; close(); continue }
                if (r < 0) {
                    close()
                    val s = one.source
                    finished += EmergencyFile.Item(s.kind, s.name, one.size, s.modified, s.count, s.mark, one.extents)
                    continue
                }
                val last = one.extents.lastOrNull()
                if (last != null && last.piece == n && last.at + last.length == plain) one.extents[one.extents.lastIndex] = EmergencyFile.Extent(n, last.at, last.length + r)
                else if (r > 0) one.extents += EmergencyFile.Extent(n, plain, r.toLong())
                one.size += r; plain += r; done += r
                if (r > 0) return r
            }
            ended = true
            return -1
        }
        override fun close() { now?.let { runCatching { it.stream.close() } }; now = null }
    }
}

/** Reads an emergency file that's open. What's broken is said for each thing ([CloudDamagedException]); a drive that's gone is an [EmergencyException]. */
internal class EmergencyReader(private val shelf: Shelf, val list: EmergencyFile.Listing, /** The list's hash, as the cloud's note has it. */ val sha: String) : Closeable {
    private val facts = list.pieces.associateBy { it.n }
    private val lock = Any()
    private var open: Pair<Int, Bytes>? = null
    private var held: Triple<Int, Long, ByteArray>? = null

    /** Names and sizes only: what's missing shows at once. */
    fun look(): Health {
        val missing = ArrayList<Int>(); val hurt = ArrayList<Int>()
        list.pieces.forEach { p -> when (size(p.n)) { null -> missing += p.n; p.size -> Unit; else -> hurt += p.n } }
        if (missing.size == list.pieces.size && EmergencyFile.gone(shelf)) throw EmergencyException(EmergencyException.Why.Gone)
        return Health(missing, hurt, lost { n, _ -> n in missing }, false)
    }

    private fun size(n: Int): Long? = try { shelf.open(EmergencyFile.piece(n))?.use { it.size } } catch (e: IOException) { null }
    private fun lost(bad: (Int, LongRange) -> Boolean): Set<Int> = list.items.indices.filterTo(LinkedHashSet()) { i -> list.items[i].extents.any { bad(it.piece, it.at / CloudCrypto.SEGMENT..(it.at + it.length - 1) / CloudCrypto.SEGMENT) } }

    /** Reads every byte. Each megabyte is sealed by itself, so a broken spot costs what lies on it and nothing else. */
    suspend fun check(told: (Long, Long) -> Unit = { _, _ -> }): Health {
        val job = coroutineContext
        val of = list.bytes
        var before = 0L
        val missing = ArrayList<Int>(); val bad = HashMap<Int, HashSet<Long>>()
        for (p in list.pieces) {
            if (size(p.n) == null) { if (EmergencyFile.gone(shelf)) throw EmergencyException(EmergencyException.Why.Gone); missing += p.n }
            else for (i in 0 until segments(p)) {
                job.ensureActive()
                try { segment(p, i) } catch (e: CloudDamagedException) { bad.getOrPut(p.n) { HashSet() } += i }
                told(before + minOf(p.size, (i + 1) * (CloudCrypto.SEGMENT + CloudCrypto.TAG_BYTES)), of)
            }
            before += p.size
        }
        // Longer than it was, or another beginning: nothing in it is lost, but it isn't the piece that was written.
        val changed = list.pieces.filter { it.n !in missing && it.n !in bad && (size(it.n) != it.size || !headed(it)) }.map { it.n }
        return Health(missing, (bad.keys + changed).sorted(), lost { n, some -> n in missing || bad[n]?.let { b -> some.any { it in b } } == true }, true)
    }

    private fun headed(p: EmergencyFile.Piece): Boolean = synchronized(lock) { ByteArray(CloudCrypto.HEADER_BYTES).let { h -> runCatching { piece(p.n).fill(0, h) }.getOrDefault(0) == h.size && h.contentEquals(CloudCrypto.header(p.prefix)) } }
    private fun segments(p: EmergencyFile.Piece): Long = if (p.plain == 0L) 1 else (p.plain + CloudCrypto.SEGMENT - 1) / CloudCrypto.SEGMENT

    private fun piece(n: Int): Bytes {
        open?.let { (m, b) -> if (m == n) return b; runCatching { b.close() }; open = null }
        return (try { shelf.open(EmergencyFile.piece(n)) } catch (e: IOException) { null })?.also { open = n to it } ?: throw broken()
    }

    private fun broken(): Exception { runCatching { open?.second?.close() }; open = null; return if (EmergencyFile.gone(shelf)) EmergencyException(EmergencyException.Why.Gone) else CloudDamagedException("A piece is damaged.") }

    private fun segment(p: EmergencyFile.Piece, i: Long): ByteArray = synchronized(lock) {
        held?.let { (n, k, plain) -> if (n == p.n && k == i) return plain }
        val last = i == segments(p) - 1
        val whole = CloudCrypto.SEGMENT + CloudCrypto.TAG_BYTES
        val sealed = ByteArray(if (last) (p.size - CloudCrypto.HEADER_BYTES - i * whole).toInt() else whole)
        val n = try { piece(p.n).fill(CloudCrypto.HEADER_BYTES + i * whole, sealed) } catch (e: IOException) { throw broken() }
        if (n < sealed.size) throw broken()
        val plain = try { CloudCrypto.decryptSegment(p.key, CloudCrypto.header(p.prefix), i, last, sealed) } catch (e: CloudLockedException) { throw CloudDamagedException("A piece is damaged or was changed.") }
        held = Triple(p.n, i, plain)
        plain
    }

    /** Writes [item]'s content to [to]. */
    fun read(item: EmergencyFile.Item, to: OutputStream, told: (Long) -> Unit = {}) {
        var done = 0L
        for (e in item.extents) {
            val p = facts[e.piece] ?: throw CloudDamagedException("A piece is missing.")
            var at = e.at; val end = e.at + e.length
            while (at < end) {
                val plain = segment(p, at / CloudCrypto.SEGMENT)
                val from = (at % CloudCrypto.SEGMENT).toInt()
                val n = minOf(plain.size - from.toLong(), end - at).toInt()
                if (n <= 0) throw CloudDamagedException("A piece is shorter than its list says.")
                to.write(plain, from, n)
                at += n; done += n; told(done)
            }
        }
    }

    fun bytes(item: EmergencyFile.Item): ByteArray = ByteArrayOutputStream().also { read(item, it) }.toByteArray()

    override fun close() = synchronized(lock) { open?.let { runCatching { it.second.close() } }; open = null; held = null; runCatching { shelf.close() }; Unit }
}
