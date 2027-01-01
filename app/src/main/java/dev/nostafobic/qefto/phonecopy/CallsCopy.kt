package dev.nostafobic.qefto.phonecopy

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.provider.CallLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/** One call: when, with whom, how long, and Android's own word for what kind it was ([CallLog.Calls.TYPE]). */
internal data class Call(val at: Long, val number: String, val type: Int, val seconds: Long, val name: String = "", val shown: Int = CallLog.Calls.PRESENTATION_ALLOWED, val video: Boolean = false) {
    /** Two writings of one call: the same moment, kind and number. */
    val key: String get() = "$at:$type:${SameNumber.key(number)}"
}

/** The call history's file: everything in one, the newest last, gzipped JSON. */
internal object CallsFile {
    fun pack(calls: List<Call>): ByteArray = zipped(JSONObject().put("v", 1).put("calls", JSONArray(calls.map { c -> JSONArray(listOf(c.at, c.number, c.type, c.seconds, c.name, c.shown, if (c.video) 1 else 0)) })).toString())

    fun read(bytes: ByteArray): List<Call> = JSONObject(unzipped(bytes)).getJSONArray("calls").let { a ->
        (0 until a.length()).map { a.getJSONArray(it) }.map { c -> Call(c.getLong(0), c.getString(1), c.getInt(2), c.getLong(3), c.getString(4), c.getInt(5), c.getInt(6) == 1) }
    }

    /** The history so far and what's on the phone now, each call once. [keepDeleted]: those deleted on the phone stay. */
    fun merged(before: List<Call>, now: List<Call>, keepDeleted: Boolean): List<Call> =
        ((if (keepDeleted) before else emptyList()) + now).associateBy { it.key }.values.sortedWith(compareBy({ it.at }, { it.key }))
}

/** The phone's call history (docs/v3/04-contacts-and-calls.md): one file that only grows, so a call deleted later stays in it. */
internal object CallsCopy : CopySource {
    override val kind = CopyKind.Calls
    /** Each file holds everything; the one before it stays until the next, in case that one is ever damaged. */
    override val keep = 2
    override fun allowed(context: Context) = granted(context, Manifest.permission.READ_CALL_LOG)

    override suspend fun count(context: Context): Int? = if (!allowed(context)) null else withContext(Dispatchers.IO) {
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls._ID), null, null, null)?.use { it.count }
    }

    /** How many came in, went out and were missed, for the page. */
    suspend fun sources(context: Context): Triple<Int, Int, Int> = calls(context).let { all ->
        Triple(all.count { it.type == CallLog.Calls.INCOMING_TYPE || it.type == CallLog.Calls.ANSWERED_EXTERNALLY_TYPE }, all.count { it.type == CallLog.Calls.OUTGOING_TYPE },
            all.count { it.type != CallLog.Calls.INCOMING_TYPE && it.type != CallLog.Calls.OUTGOING_TYPE && it.type != CallLog.Calls.ANSWERED_EXTERNALLY_TYPE })
    }

    override suspend fun take(context: Context, before: suspend () -> ByteArray?): Taken {
        val old = before()?.let { CallsFile.read(it) }.orEmpty()
        val book = SwitchBook.get(context)
        // What another account already had when the copies moved here stays there ([SwitchState.moved]).
        val there = book.moved[kind]
        val now = calls(context).let { all -> if (there == null) all else all.filter { it.at > there.at } }
        val all = CallsFile.merged(old, now, book.keepDeletedCalls)
        val known = old.mapTo(HashSet()) { it.key }
        val count = if (there == null) all.size else there.count + all.count { it.at > there.at }
        return Taken(count, CallsFile.pack(all), news = if (old.isEmpty() && there == null) 0 else all.count { it.key !in known }, empty = all.isEmpty() && there != null)
    }

    suspend fun calls(context: Context): List<Call> = withContext(Dispatchers.IO) {
        val out = ArrayList<Call>()
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.DATE, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER_PRESENTATION, CallLog.Calls.FEATURES),
            null, null, "${CallLog.Calls.DATE} ASC")?.use { c ->
            while (c.moveToNext()) out += Call(c.getLong(0), c.getString(1).orEmpty(), c.getInt(2), c.getLong(3), c.getString(4).orEmpty(), c.getInt(5), c.getInt(6) and CallLog.Calls.FEATURES_VIDEO != 0)
        }
        out
    }

    data class Back(val back: Int, val there: Int)

    /** Adds the calls that aren't in the phone's history yet, in lots, so a stop loses nothing and a second time goes on. */
    suspend fun bringBack(context: Context, calls: List<Call>, stopped: () -> Boolean = { false }, progress: (Int) -> Unit = {}): Back = withContext(Dispatchers.IO) {
        val here = calls(context).mapTo(HashSet()) { it.key }
        var back = 0; var there = 0; var done = 0
        for (lot in calls.chunked(100)) {
            coroutineContext.ensureActive()
            if (stopped()) break
            val new = lot.filter { here.add(it.key) }
            there += lot.size - new.size
            if (new.isNotEmpty()) back += context.contentResolver.bulkInsert(CallLog.Calls.CONTENT_URI, new.map { c ->
                ContentValues().apply {
                    put(CallLog.Calls.DATE, c.at); put(CallLog.Calls.NUMBER, c.number); put(CallLog.Calls.TYPE, c.type); put(CallLog.Calls.DURATION, c.seconds)
                    put(CallLog.Calls.NUMBER_PRESENTATION, c.shown); put(CallLog.Calls.FEATURES, if (c.video) CallLog.Calls.FEATURES_VIDEO else 0)
                    // Not new: the phone shouldn't ring out old missed calls as if they'd just come.
                    put(CallLog.Calls.NEW, 0); put(CallLog.Calls.IS_READ, 1)
                    if (c.name.isNotEmpty()) put(CallLog.Calls.CACHED_NAME, c.name)
                }
            }.toTypedArray())
            done += lot.size
            progress(done)
        }
        Back(back, there)
    }
}
