package dev.nostafobic.qefto

import android.Manifest
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import dev.nostafobic.qefto.phonecopy.Call
import dev.nostafobic.qefto.phonecopy.CallsCopy
import dev.nostafobic.qefto.phonecopy.CallsFile
import dev.nostafobic.qefto.phonecopy.ContactsCopy
import dev.nostafobic.qefto.phonecopy.ContactsFile
import dev.nostafobic.qefto.phonecopy.ContactsFrom
import dev.nostafobic.qefto.phonecopy.CopyKind
import dev.nostafobic.qefto.phonecopy.KindState
import dev.nostafobic.qefto.phonecopy.Person
import dev.nostafobic.qefto.phonecopy.SwitchBook
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 3.0.0 (docs/v3/04-contacts-and-calls.md › Done when): 1,000 contacts and 2,000 calls are copied, erased and brought back the
 * same, twice in a row without a double, and a stop in the middle loses nothing. Against small stand-ins for Android's own
 * contacts and call log, which keep rows as the real ones do; the real ones are still to be tried on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneBackTest {
    /** Rows in tables, found by the last part of their address. Only what Qefto asks for. */
    open class Rows : ContentProvider() {
        val tables = HashMap<String, java.util.TreeMap<Long, ContentValues>>()
        private var next = 1L
        fun table(uri: Uri): java.util.TreeMap<Long, ContentValues> = tables.getOrPut(uri.pathSegments.firstOrNull { it.toLongOrNull() == null } ?: "rows") { java.util.TreeMap() }
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = next++
            val row = ContentValues(values).apply { put("_id", id) }
            // Android joins raw contacts into people; here each is its own person unless the test says otherwise.
            if (uri.path == "/raw_contacts") { if (!row.containsKey("contact_id")) row.put("contact_id", id); if (!row.containsKey("deleted")) row.put("deleted", 0) }
            table(uri)[id] = row
            return ContentUris.withAppendedId(uri, id)
        }
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = table(uri).size.also { table(uri).clear() }
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            val columns = projection ?: arrayOf("_id")
            val out = MatrixCursor(columns)
            var rows = (if (uri.path == "/contacts") table(ContactsContract.RawContacts.CONTENT_URI) else table(uri)).values.toList()
            if (order?.startsWith("raw_contact_id") == true) rows = rows.sortedBy { it.getAsLong("raw_contact_id") }
            if (order?.startsWith("date") == true) rows = rows.sortedBy { it.getAsLong("date") }
            rows.forEach { row -> out.addRow(columns.map { row.get(it) }) }
            return out
        }
    }

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var contacts: Rows
    private lateinit var log: Rows

    @Before fun phone() {
        SwitchBook.resetForTest(context)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG)
        contacts = Robolectric.buildContentProvider(Rows::class.java).create(ContactsContract.AUTHORITY).get()
        log = Robolectric.buildContentProvider(Rows::class.java).create(CallLog.AUTHORITY).get()
    }
    @After fun end() = SwitchBook.resetForTest(context)

    /** A person as Android keeps one: a raw contact and its rows. */
    private fun save(name: String, number: String?, type: String? = null, photo: ByteArray? = null, person: Long? = null, starred: Int = 0): Long {
        val raw = ContentUris.parseId(contacts.insert(ContactsContract.RawContacts.CONTENT_URI, ContentValues().apply { put("account_type", type); put("starred", starred); person?.let { put("contact_id", it) } }))
        fun row(kind: String, vararg values: Pair<Int, String>, blob: ByteArray? = null) = contacts.insert(ContactsContract.Data.CONTENT_URI, ContentValues().apply { put("raw_contact_id", raw); put("mimetype", kind); values.forEach { (n, v) -> put("data$n", v) }; blob?.let { put("data15", it) } })
        row(Person.NAME, 1 to name, 2 to name)
        number?.let { row(Person.PHONE, 1 to it, 2 to "2") }
        photo?.let { row(Person.PHOTO, blob = it) }
        return raw
    }

    private fun erase() { contacts.tables.clear(); log.tables.clear() }

    @Test fun aThousandContactsComeBackOnce() = runBlocking {
        for (i in 1..1_000) save("Person $i", "0171${1_000_000 + i}", if (i % 3 == 0) "com.android.sim" else null, if (i % 20 == 0) ByteArray(400) { it.toByte() } else null, starred = if (i % 100 == 0) 1 else 0)
        val before = ContactsCopy.people(context)
        assertEquals(1_000, before.size)
        val file = ContactsCopy.take(context) { null }.bytes
        erase()
        assertEquals(0, ContactsCopy.count(context))
        val copy = ContactsFile.read(file)
        assertEquals("copied as they were", before, copy)
        // Stopped after three hundred, then again from the start.
        var asked = 0
        assertEquals(300, ContactsCopy.bringBack(context, copy, stopped = { asked++ == 300 }).back)
        val rest = ContactsCopy.bringBack(context, copy)
        assertEquals("it goes on where it was", listOf(700, 300), listOf(rest.back, rest.there))
        val after = ContactsCopy.people(context)
        assertEquals(before.map { it.name to it.numbers }, after.map { it.name to it.numbers })
        assertEquals("stars", before.map { it.starred }, after.map { it.starred })
        assertArrayEquals("pictures", before[19].parts[0].rows.last().blob, after[19].parts[0].rows.last().blob)
        assertEquals("a second time adds nobody", 0, ContactsCopy.bringBack(context, copy).back)
        assertEquals(1_000, ContactsCopy.people(context).size)
    }

    @Test fun whoeverIsThereAlreadyIsntDoubled() = runBlocking {
        save("Mina apa", "01712345678"); save("Dr. Selim", null)
        val copy = ContactsCopy.people(context)
        erase()
        // Google brought Mina back, her number written its own way, and another Dr. Selim has a number.
        save("Mina Apa", "+880 1712-345678", "com.google"); save("Gas", "16247")
        val back = ContactsCopy.bringBack(context, copy)
        assertEquals(listOf(1, 1), listOf(back.back, back.there))
        assertEquals(listOf("Mina Apa", "Gas", "Dr. Selim"), ContactsCopy.people(context).map { it.name })
    }

    /** Contacts of a Google account are left to it while it's on the phone, or everyone would be there twice once it syncs. */
    @Test fun googlesOwnAreLeftToGoogle() = runBlocking {
        save("Farhana", "01711111111", "com.google"); save("Landlord", "01722222222")
        // One person from two accounts: joined as Android joins them, and Google's to bring.
        val joined = save("Nadia", "01733333333", "com.google", person = 77); save("Nadia", "01733333333", person = 77)
        assertTrue(joined > 0)
        val copy = ContactsCopy.people(context)
        assertEquals(3, copy.size)
        assertEquals(mapOf(ContactsFrom.Google to listOf("Farhana", "Nadia"), ContactsFrom.Phone to listOf("Landlord")), ContactsCopy.sources(context))
        erase()
        val accounts = android.accounts.AccountManager.get(context)
        shadowOf(accounts).addAccount(android.accounts.Account("me", "com.google"))
        assertEquals(ContactsCopy.Back(back = 1, there = 0, google = 2), ContactsCopy.bringBack(context, copy))
        assertEquals("asked for by hand, they come too", 2, ContactsCopy.bringBack(context, copy, withGoogle = true).back)
        assertEquals("joined into one, its rows once", 1, ContactsCopy.people(context).first { it.name == "Nadia" }.numbers.size)
    }

    private fun call(at: Long, number: String, type: Int) = log.insert(CallLog.Calls.CONTENT_URI, ContentValues().apply { put("date", at); put("number", number); put("type", type); put("duration", at % 90); put("name", "N$at"); put("presentation", 1); put("features", 0) })

    @Test fun twoThousandCallsComeBackOnce() = runBlocking {
        for (i in 1..2_000) call(i * 60_000L, "0171${1_000_000 + i}", i % 3 + 1)
        val before = CallsCopy.calls(context)
        val file = CallsCopy.take(context) { null }.bytes
        erase()
        var asked = 0
        assertEquals(700, CallsCopy.bringBack(context, CallsFile.read(file), stopped = { asked++ == 7 }).back)
        assertEquals(CallsCopy.Back(1_300, 700), CallsCopy.bringBack(context, CallsFile.read(file)))
        assertEquals("the same calls", before, CallsCopy.calls(context))
        assertEquals("a second time adds none", CallsCopy.Back(0, 2_000), CallsCopy.bringBack(context, CallsFile.read(file)))
        assertTrue("old missed calls don't ring out as new", log.tables.values.single().values.all { it.getAsInteger("new") == 0 && it.getAsInteger("is_read") == 1 })
    }

    @Test fun aDeletedCallStaysInTheHistoryAndAnotherAccountGetsOnlyTheNew() = runBlocking {
        SwitchBook.setUp(context, setOf(CopyKind.Calls))
        for (i in 1..10) call(i * 1_000L, "0171${1_000_000 + i}", 1)
        val first = CallsCopy.take(context) { null }
        assertEquals(10, first.count)
        erase(); call(20_000, "01999999999", 2)
        val second = CallsCopy.take(context) { first.bytes }
        assertEquals("ten deleted, one new", listOf(11, 1), listOf(second.count, second.news))
        // The copies move to another account: it starts with what comes after.
        SwitchBook.update(context) { it.copy(moved = mapOf(CopyKind.Calls to KindState(20_000, 11, "x"))) }
        assertTrue("nothing yet", CallsCopy.take(context) { null }.empty)
        call(30_000, "01888888888", 1)
        val third = CallsCopy.take(context) { null }
        assertEquals(listOf(12, 1, 1), listOf(third.count, third.news, CallsFile.read(third.bytes).size))
        assertEquals(listOf(Call(30_000, "01888888888", 1, 30_000L % 90, "N30000")), CallsFile.read(third.bytes))
    }
}
