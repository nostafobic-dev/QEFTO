package dev.nostafobic.qefto.phonecopy

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.cloud.DeviceSecrets
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Where an emergency file goes. [away]: there it's off this phone. [key] is written down and must never change. */
internal enum class Where(val key: String, private val called: String, @param:DrawableRes val icon: Int, val away: Boolean) {
    Usb("usb", msg("USB drive"), R.drawable.ic_usb, true),
    Card("card", msg("SD card"), R.drawable.ic_sdcard, true),
    Device("device", msg("Another device"), R.drawable.ic_devices, true),
    Phone("phone", msg("This phone"), R.drawable.ic_phone, false),
    /** A place another app lends: Qefto can't see where that really is, so it's never called safe. */
    Else("else", msg("Another place"), R.drawable.ic_folder, false);

    val title: String get() = tr(called)
    companion object { fun of(key: String): Where = entries.firstOrNull { it.key == key } ?: Else }
}

/** A file that was made. Its content isn't here, only how much of what is in it. [place]: the drive's or the device's own name. */
@Immutable
internal data class MadeFile(val id: String, val at: Long, val where: Where, val place: String, val name: String, val everything: Boolean, val bytes: Long, val pieces: Int,
    /** It opens with the cloud's passphrase. */ val cloud: Boolean, val sha: String, val missed: Int = 0, val counts: Map<Piece, Int> = emptyMap(),
    /** For another device: it has arrived there. */ val arrived: Boolean = true, val phone: String = "") {
    /** Off this phone, arrived, read back and compared. */
    val safe: Boolean get() = where.away && arrived
}

/** One being made. [target]: the folder, the picked place's address, or the .zip for another device. [key]: the file's own, sealed for this phone, so that it can go on after a stop. */
@Immutable
internal data class Making(val id: String, val at: Long, val where: Where, val place: String, val target: String, val name: String, val everything: Boolean, val lock: String, val key: String, val device: String = "")

@Immutable
internal data class EmergencyState(val making: Making? = null, val last: MadeFile? = null, /** Made, but the cloud has no note of them yet. */ val notes: List<MadeFile> = emptyList())

internal object EmergencyBook {
    private const val PREFS = "qefto.switch.emergency"
    private val now = MutableStateFlow<EmergencyState?>(null)
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun state(context: Context): StateFlow<EmergencyState> { get(context); @Suppress("UNCHECKED_CAST") return now.asStateFlow() as StateFlow<EmergencyState> }
    @Synchronized fun get(context: Context): EmergencyState = now.value ?: read(prefs(context).getString("state", null)).also { now.value = it }
    @Synchronized fun update(context: Context, change: (EmergencyState) -> EmergencyState): EmergencyState {
        val next = change(get(context))
        if (next != now.value) { prefs(context).edit().putString("state", json(next).toString()).apply(); now.value = next }
        return next
    }
    internal fun resetForTest(context: Context) { prefs(context).edit().clear().commit(); now.value = null }
    internal fun forgetForTest() { now.value = null }

    /** Keys wait sealed by Android's own key store, as the cloud's do; stand-ins in tests. */
    internal var seal: (Context, ByteArray) -> String = { c, key -> DeviceSecrets(c, PREFS).seal(key) }
    internal var open: (Context, String) -> ByteArray? = { c, sealed -> DeviceSecrets(c, PREFS).open(sealed) }

    private fun json(f: MadeFile) = JSONObject().put("id", f.id).put("at", f.at).put("where", f.where.key).put("place", f.place).put("name", f.name).put("all", f.everything).put("bytes", f.bytes).put("pieces", f.pieces)
        .put("cloud", f.cloud).put("sha", f.sha).put("missed", f.missed).put("counts", JSONObject().also { o -> f.counts.forEach { (k, v) -> o.put(k.key, v) } }).put("arrived", f.arrived).put("phone", f.phone)
    private fun made(o: JSONObject) = MadeFile(o.getString("id"), o.getLong("at"), Where.of(o.getString("where")), o.optString("place"), o.optString("name"), o.optBoolean("all"), o.optLong("bytes"), o.optInt("pieces"),
        o.optBoolean("cloud"), o.optString("sha"), o.optInt("missed"), Piece.entries.mapNotNull { p -> o.optJSONObject("counts")?.takeIf { it.has(p.key) }?.let { p to it.getInt(p.key) } }.toMap(), o.optBoolean("arrived", true), o.optString("phone"))

    internal fun json(s: EmergencyState): JSONObject = JSONObject().put("v", 1).put("notes", JSONArray(s.notes.map(::json))).also { o ->
        s.last?.let { o.put("last", json(it)) }
        s.making?.let { m -> o.put("making", JSONObject().put("id", m.id).put("at", m.at).put("where", m.where.key).put("place", m.place).put("target", m.target).put("name", m.name).put("all", m.everything).put("lock", m.lock).put("key", m.key).put("device", m.device)) }
    }
    internal fun read(text: String?): EmergencyState = runCatching {
        val o = JSONObject(text ?: return EmergencyState())
        EmergencyState(o.optJSONObject("making")?.let { m -> Making(m.getString("id"), m.getLong("at"), Where.of(m.getString("where")), m.optString("place"), m.getString("target"), m.getString("name"), m.optBoolean("all"), m.getString("lock"), m.getString("key"), m.optString("device")) },
            o.optJSONObject("last")?.let(::made), o.optJSONArray("notes")?.let { a -> (0 until a.length()).map { made(a.getJSONObject(it)) } }.orEmpty())
    }.getOrDefault(EmergencyState())
}
