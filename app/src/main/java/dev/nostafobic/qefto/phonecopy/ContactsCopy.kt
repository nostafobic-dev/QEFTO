package dev.nostafobic.qefto.phonecopy

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.design.msg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.coroutineContext

/** Where a contact lives on the phone, as people think of it. */
enum class ContactsFrom(val key: String, val called: String, @param:DrawableRes val icon: Int) {
    Google("google", msg("Google"), R.drawable.ic_google),
    Phone("phone", msg("This phone"), R.drawable.ic_phone),
    Sim("sim", msg("SIM card"), R.drawable.ic_sim),
    Other("other", msg("Other accounts"), R.drawable.ic_person);

    companion object {
        /** By the account's type; none at all, and the makers' names for the phone's own, are the phone. */
        fun of(type: String?): ContactsFrom {
            val t = type.orEmpty().lowercase(Locale.ROOT)
            return when {
                t == "com.google" -> Google
                Regex("(^|[._])(sim|usim|icc|ruim)([0-9]*)([._]|$)").containsMatchIn(t) || "sim_account" in t || "simcontact" in t -> Sim
                t.isEmpty() || t.endsWith(".phone") || "localphone" in t || "local" in t || t.startsWith("vnd.sec.contact.phone") || t == "com.android.contacts.default" -> Phone
                else -> Other
            }
        }
    }
}

/** One row of a contact's data: its kind and Android's own fifteen columns, as far as they're filled. [blob]: a picture. */
internal class ContactRow(val kind: String, val values: Map<Int, String>, val blob: ByteArray? = null) {
    override fun equals(other: Any?) = other is ContactRow && kind == other.kind && values == other.values && blob.contentEquals(other.blob)
    override fun hashCode() = kind.hashCode() * 31 + values.hashCode()
}

/** One person, joined the way Android joins them: [parts] are what each account knows. */
internal data class Person(val parts: List<Part>, val starred: Boolean) {
    data class Part(val account: String, val rows: List<ContactRow>, val groups: List<String>)

    private val rows get() = parts.flatMap { it.rows }
    val name: String get() = rows.firstOrNull { it.kind == NAME }?.values?.get(1).orEmpty().ifBlank { rows.firstOrNull { it.kind == ORG }?.values?.get(1).orEmpty() }.ifBlank { numbers.firstOrNull() ?: mails.firstOrNull().orEmpty() }
    val numbers: List<String> get() = rows.filter { it.kind == PHONE }.mapNotNull { it.values[1] }
    val mails: List<String> get() = rows.filter { it.kind == MAIL }.mapNotNull { it.values[1] }
    /** The account that brings this person back by itself comes first, then the phone, then the SIM. */
    val from: ContactsFrom get() = parts.minOfOrNull { ContactsFrom.of(it.account) } ?: ContactsFrom.Phone

    /** The same person: the same name with a number or an address in common, or the same name where one has neither. */
    fun sameAs(other: Person): Boolean = name.trim().equals(other.name.trim(), ignoreCase = true) &&
        (numbers.any { a -> other.numbers.any { SameNumber.same(a, it) } } || mails.any { a -> other.mails.any { it.equals(a, ignoreCase = true) } } ||
            numbers.isEmpty() && mails.isEmpty() || other.numbers.isEmpty() && other.mails.isEmpty())

    companion object {
        const val NAME = CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
        const val ORG = CommonDataKinds.Organization.CONTENT_ITEM_TYPE
        const val PHONE = CommonDataKinds.Phone.CONTENT_ITEM_TYPE
        const val MAIL = CommonDataKinds.Email.CONTENT_ITEM_TYPE
        const val PHOTO = CommonDataKinds.Photo.CONTENT_ITEM_TYPE
        const val GROUP = CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE
    }
}

/** A contacts copy as it's written: gzipped JSON, the same bytes for the same contacts. */
internal object ContactsFile {
    fun pack(people: List<Person>): ByteArray {
        val all = JSONArray(people.map { p ->
            JSONObject().put("s", p.starred).put("p", JSONArray(p.parts.map { part ->
                JSONObject().put("a", part.account).put("g", JSONArray(part.groups)).put("d", JSONArray(part.rows.map { row ->
                    JSONObject().put("k", row.kind).also { o -> row.values.toSortedMap().forEach { (i, v) -> o.put(i.toString(), v) } }.also { o -> row.blob?.let { o.put("b", Base64.getEncoder().encodeToString(it)) } }
                }))
            }))
        })
        return zipped(JSONObject().put("v", 1).put("people", all).toString())
    }

    fun read(bytes: ByteArray): List<Person> {
        val all = JSONObject(unzipped(bytes)).getJSONArray("people")
        return (0 until all.length()).map { all.getJSONObject(it) }.map { p ->
            val parts = p.getJSONArray("p")
            Person((0 until parts.length()).map { parts.getJSONObject(it) }.map { part ->
                val rows = part.getJSONArray("d"); val groups = part.getJSONArray("g")
                Person.Part(part.getString("a"), (0 until rows.length()).map { rows.getJSONObject(it) }.map { row ->
                    ContactRow(row.getString("k"), row.keys().asSequence().mapNotNull { key -> key.toIntOrNull()?.let { it to row.getString(key) } }.toMap(),
                        row.optString("b").takeIf { it.isNotEmpty() }?.let { Base64.getDecoder().decode(it) })
                }, (0 until groups.length()).map { groups.getString(it) })
            }, p.optBoolean("s"))
        }
    }

    /** What changed from [before] to [after]: who came and who went, by name and numbers. */
    fun changes(before: List<Person>, after: List<Person>): Pair<List<Person>, List<Person>> {
        fun key(p: Person) = p.name.trim().lowercase(Locale.ROOT)
        val old = before.groupBy(::key); val new = after.groupBy(::key)
        return after.filter { p -> old[key(p)].orEmpty().none { it.sameAs(p) } } to before.filter { p -> new[key(p)].orEmpty().none { it.sameAs(p) } }
    }
}

internal fun zipped(text: String): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()
internal fun unzipped(bytes: ByteArray): String = GZIPInputStream(ByteArrayInputStream(bytes)).use { String(it.readBytes()) }

/** The phone's contacts (docs/v3/04-contacts-and-calls.md). Names and numbers never go into the log. */
internal object ContactsCopy : CopySource {
    override val kind = CopyKind.Contacts
    override fun allowed(context: Context) = granted(context, Manifest.permission.READ_CONTACTS)

    override suspend fun count(context: Context): Int? = if (!allowed(context)) null else withContext(Dispatchers.IO) {
        context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts._ID), null, null, null)?.use { it.count }
    }

    /** How many live where, for the page: each person once. */
    suspend fun sources(context: Context): Map<ContactsFrom, List<String>> = people(context, pictures = false).groupBy({ it.from }, { it.name })

    override suspend fun take(context: Context, before: suspend () -> ByteArray?): Taken {
        val people = people(context)
        val last = SwitchBook.get(context).kinds[kind]?.count ?: 0
        return Taken(people.size, ContactsFile.pack(people), news = (people.size - last).coerceAtLeast(if (last == 0) 0 else 1))
    }

    /** What apps such as WhatsApp add to a contact is theirs, and comes back with them: only accounts that can be written to count. */
    private fun appOnly(): Set<String> = runCatching {
        ContentResolver.getSyncAdapterTypes().filter { it.authority == ContactsContract.AUTHORITY && !it.supportsUploading() }.mapTo(HashSet()) { it.accountType }
    }.getOrDefault(emptySet())

    suspend fun people(context: Context, pictures: Boolean = true): List<Person> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val skip = appOnly()
        class Raw(val person: Long, val account: String, val starred: Boolean) { val rows = ArrayList<ContactRow>(); val groups = ArrayList<String>() }
        val raws = LinkedHashMap<Long, Raw>()
        resolver.query(ContactsContract.RawContacts.CONTENT_URI, arrayOf(ContactsContract.RawContacts._ID, ContactsContract.RawContacts.CONTACT_ID, ContactsContract.RawContacts.ACCOUNT_TYPE, ContactsContract.RawContacts.STARRED),
            "${ContactsContract.RawContacts.DELETED} = 0", null, ContactsContract.RawContacts._ID)?.use { c ->
            while (c.moveToNext()) {
                val type = c.getString(2).orEmpty()
                if (type !in skip && !c.isNull(1)) raws[c.getLong(0)] = Raw(c.getLong(1), type, c.getInt(3) != 0)
            }
        }
        coroutineContext.ensureActive()
        val groups = HashMap<String, String>()
        resolver.query(ContactsContract.Groups.CONTENT_URI, arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE), "${ContactsContract.Groups.DELETED} = 0", null, null)?.use { c ->
            while (c.moveToNext()) c.getString(1)?.let { groups[c.getString(0)] = it }
        }
        val columns = arrayOf(ContactsContract.Data.RAW_CONTACT_ID, ContactsContract.Data.MIMETYPE) + (1..14).map { "data$it" } + if (pictures) arrayOf(ContactsContract.Data.DATA15) else emptyArray()
        resolver.query(ContactsContract.Data.CONTENT_URI, columns, null, null, "${ContactsContract.Data.RAW_CONTACT_ID}, ${ContactsContract.Data._ID}")?.use { c ->
            while (c.moveToNext()) {
                val raw = raws[c.getLong(0)] ?: continue
                val mime = c.getString(1) ?: continue
                if (mime == Person.GROUP) { c.getString(2)?.let { groups[it] }?.let { raw.groups += it }; continue }
                if (mime == Person.PHOTO && !pictures) continue
                // A picture's number in the phone's own store means nothing elsewhere: the picture itself is taken.
                val values = (1..14).mapNotNull { i -> if (mime == Person.PHOTO && i == 14) null else c.getString(i + 1)?.takeIf { it.isNotEmpty() }?.let { i to it } }.toMap()
                val small = if (pictures && c.getType(16) == android.database.Cursor.FIELD_TYPE_BLOB) c.getBlob(16) else null
                // Google brings its own pictures back in full; for the others the large one goes along.
                val picture = if (mime == Person.PHOTO && ContactsFrom.of(raw.account) != ContactsFrom.Google) c.getString(15)?.toLongOrNull()?.let { large(resolver, it) } ?: small else small
                if (mime == Person.PHOTO && picture == null) continue
                raw.rows += ContactRow(mime, values, picture)
            }
        }
        raws.values.filter { it.rows.isNotEmpty() }.groupBy { it.person }.map { (_, parts) -> Person(parts.map { Person.Part(it.account, it.rows, it.groups.sorted()) }, parts.any { it.starred }) }
    }

    private fun large(resolver: ContentResolver, id: Long): ByteArray? = runCatching {
        resolver.openInputStream(android.content.ContentUris.withAppendedId(ContactsContract.DisplayPhoto.CONTENT_URI, id))?.use { it.readBytes() }?.takeIf { it.size in 1..MAX_PICTURE }
    }.getOrNull()

    /** What bringing back did: [back] added, [there] already on the phone, [google] left to the Google account. */
    data class Back(val back: Int, val there: Int, val google: Int)

    /**
     * Adds [people] that aren't on the phone yet. Nothing there is changed and nobody doubles: a number counts as the same
     * with +880 or 0 in front. Those that came with a Google account are left to it while that account is on this phone
     * ([withGoogle] brings them all the same). [stopped] is asked between people: what's done stays, and a second time goes on.
     */
    suspend fun bringBack(context: Context, people: List<Person>, withGoogle: Boolean = false, stopped: () -> Boolean = { false }, progress: (Int) -> Unit = {}): Back = withContext(Dispatchers.IO) {
        val here = people(context, pictures = false).groupByTo(HashMap()) { it.name.trim().lowercase(Locale.ROOT) }
        val google = !withGoogle && runCatching { android.accounts.AccountManager.get(context).getAccountsByType("com.google").isNotEmpty() }.getOrDefault(false)
        var back = 0; var there = 0; var left = 0
        val account = placeForNew(context)
        for ((i, person) in people.withIndex()) {
            coroutineContext.ensureActive()
            if (stopped()) break
            val key = person.name.trim().lowercase(Locale.ROOT)
            when {
                here[key].orEmpty().any { it.sameAs(person) } -> there++
                google && person.from == ContactsFrom.Google -> left++
                else -> { add(context, person, account); here.getOrPut(key) { ArrayList() }.add(person); back++ }
            }
            progress(i + 1)
        }
        Back(back, there, left)
    }

    /** One person in one go, so a stop never leaves half of one. */
    private fun add(context: Context, person: Person, account: Pair<String, String>?) {
        val ops = ArrayList<ContentProviderOperation>()
        ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, account?.first).withValue(ContactsContract.RawContacts.ACCOUNT_NAME, account?.second)
            .withValue(ContactsContract.RawContacts.STARRED, if (person.starred) 1 else 0).build()
        // What two accounts both knew goes in once.
        val seen = HashSet<ContactRow>()
        for (row in person.parts.flatMap { it.rows }) {
            if (row.kind == Person.NAME && seen.any { it.kind == Person.NAME } || row.kind == Person.PHOTO && seen.any { it.kind == Person.PHOTO } || !seen.add(row)) continue
            ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, row.kind).also { op -> row.values.forEach { (n, v) -> op.withValue("data$n", v) }; row.blob?.let { op.withValue(ContactsContract.Data.DATA15, it) } }.build()
        }
        context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
    }

    /** Where the phone wants new contacts: its own memory, or the account that was chosen for them, where Android insists on it (16 and newer). */
    private fun placeForNew(context: Context): Pair<String, String>? = if (Build.VERSION.SDK_INT < 36) null else runCatching {
        val state = ContactsContract.RawContacts.DefaultAccount.getDefaultAccountForNewContacts(context.contentResolver)
        if (state.state == ContactsContract.RawContacts.DefaultAccount.DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_CLOUD) state.account?.let { it.type to it.name } else null
    }.getOrNull()

    private const val MAX_PICTURE = 2 shl 20
}

internal fun granted(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
