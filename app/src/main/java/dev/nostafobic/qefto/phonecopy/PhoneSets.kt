package dev.nostafobic.qefto.phonecopy

import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.CloudIndex
import dev.nostafobic.qefto.cloud.CloudNode
import dev.nostafobic.qefto.cloud.CloudSource
import dev.nostafobic.qefto.cloud.CloudTransferException
import dev.nostafobic.qefto.design.msg
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 3.0.0 (docs/v3/02-switch-home.md › Where the copies go): every phone's own set in the cloud, "Phone backups / <phone> · <id>".
 * A set is known by the random name its phone took at setup, never by the model, so two phones of one model never mix and a
 * new, empty phone can't write over the old one's copies. What a copy is (whose, of what, when, how many) is in its file's
 * entry in the cloud's encrypted list, so the pages can say it without downloading anything.
 */

/** A phone's card, `phone.json` in its set: who it is, and the oldest Qefto that understands its copies ([needs]). */
data class PhoneCard(val id: String, val label: String, val android: Int, val created: Long, val needs: Int = PhoneSets.FORMAT,
    /** The other Telegram accounts this phone's copies, photos or folders are in, as people know them ("@name"): a new phone asks for them. */
    val with: List<String> = emptyList(),
    /** Its backed-up folders, by where they are on its storage ("DCIM/Camera"); null in a card that doesn't say. */
    val folders: List<String>? = null,
    /** Which accounts have what: a [CopyKind.key], "photos" or "folders", and the accounts as in [with]. */
    val where: Map<String, List<String>> = emptyMap(),
    /** What the phone is, where [label] is a name somebody gave it; empty in a card from before they could. */
    val model: String = "") {
    fun json(): JSONObject = JSONObject().put("v", PhoneSets.FORMAT).put("needs", needs).put("id", id).put("label", label).put("android", android)
        .put("created", created).put("with", org.json.JSONArray(with)).also { o -> folders?.let { o.put("folders", org.json.JSONArray(it)) } }
        .put("where", JSONObject().also { o -> where.forEach { (k, v) -> o.put(k, org.json.JSONArray(v)) } }).put("model", model)

    companion object {
        private fun list(a: org.json.JSONArray?): List<String>? = a?.let { (0 until it.length()).map { i -> it.getString(i) } }
        fun read(text: String): PhoneCard = JSONObject(text).let { PhoneCard(it.getString("id"), it.optString("label"), it.optInt("android"), it.optLong("created"), it.optInt("needs", 1), list(it.optJSONArray("with")).orEmpty(),
            list(it.optJSONArray("folders")), it.optJSONObject("where")?.let { w -> w.keys().asSequence().associateWith { k -> list(w.optJSONArray(k)).orEmpty() } }.orEmpty(), it.optString("model")) }
    }
}

/** One copy in the cloud. [kept]: cleaning up never deletes it. */
@Immutable
data class PhoneCopyFile(val node: CloudNode, val phone: String, val kind: CopyKind, val at: Long, val count: Int) {
    val kept: Boolean get() = node.name.contains(PhoneSets.KEPT)
}

/** A phone in the cloud: its folder, its name as people see it, and the newest copy of each kind. */
@Immutable
data class PhoneSet(val id: String, val folder: CloudNode, val label: String, val needs: Int, val newest: Map<CopyKind, PhoneCopyFile>, val bytes: Long) {
    val last: Long get() = newest.values.maxOfOrNull { it.at } ?: 0L
}

object PhoneSets {
    /** How the copies are written. A set that needs a newer one is shown, and says so, but isn't opened. */
    const val FORMAT = 1
    const val FOLDER = "Phone backups"
    /** In a kept copy's name; a name, because that's what the cloud's list can change. */
    const val KEPT = " · kept"

    private const val CARD = "card"
    private fun source(id: String, what: String, at: Long, count: Int) = "phone:$id:$what:$at:$count"
    /** [source], for an emergency file, which holds a set the same way. */
    internal fun mark(id: String, what: String, at: Long, count: Int) = source(id, what, at, count)
    private class Source(val id: String, val what: String, val at: Long, val count: Int)
    private fun source(node: CloudNode): Source? = node.source?.takeIf { it.startsWith("phone:") }?.split(':')?.takeIf { it.size == 5 }
        ?.let { p -> Source(p[1], p[2], p[3].toLongOrNull() ?: return null, p[4].toIntOrNull() ?: return null) }

    /** The phones in this cloud, this year's first. */
    fun all(index: CloudIndex): List<PhoneSet> {
        val ours = index.all().mapNotNull { node -> source(node)?.let { node to it } }
        return ours.filter { it.second.what == CARD }.groupBy { it.second.id }.mapNotNull { (id, cards) ->
            val (card, says) = cards.maxBy { it.second.at }
            val folder = index.get(card.parent) ?: return@mapNotNull null
            val copies = ours.filter { it.second.id == id && it.second.what != CARD }.mapNotNull { (node, s) -> CopyKind.of(s.what)?.let { PhoneCopyFile(node, id, it, s.at, s.count) } }
            PhoneSet(id, folder, folder.name.substringBeforeLast(" · "), says.count, copies.groupBy { it.kind }.mapValues { (_, list) -> list.maxBy { it.at } }, index.usage(folder.id).first)
        }.sortedByDescending { it.last }
    }

    fun of(index: CloudIndex, id: String): PhoneSet? = all(index).firstOrNull { it.id == id }

    /** Phone [id]'s copies of [kind], newest first. */
    fun copies(index: CloudIndex, id: String, kind: CopyKind): List<PhoneCopyFile> = index.all()
        .mapNotNull { node -> source(node)?.takeIf { it.id == id && it.what == kind.key }?.let { PhoneCopyFile(node, id, kind, it.at, it.count) } }.sortedByDescending { it.at }

    /** This phone's folder, made with its card if it isn't there. */
    suspend fun open(engine: CloudEngine, card: PhoneCard): PhoneSet {
        of(engine.index, card.id)?.let { return it }
        val root = engine.index.children(CloudIndex.ROOT).firstOrNull { it.folder && it.name == FOLDER } ?: engine.makeFolder(CloudIndex.ROOT, FOLDER, encrypted = true)
        // Always encrypted, whatever the cloud's own folders are (docs/v3/README.md, rule 5).
        if (!engine.encrypts(root.id)) throw CloudTransferException(msg("“{}” in your cloud isn't encrypted. Rename it, and Switch makes its own.", FOLDER))
        // A card that never arrived leaves its folder empty: it's used, not doubled.
        val name = folderName(card.label, card.id)
        val folder = engine.index.children(root.id).firstOrNull { it.folder && it.name == name && engine.index.children(it.id).isEmpty() } ?: engine.makeFolder(root.id, name, encrypted = true)
        write(engine, folder.id, card, card.created)
        return of(engine.index, card.id) ?: throw CloudTransferException(msg("Couldn't make this phone's place in your cloud."))
    }

    private fun folderName(label: String, id: String) = "$label · ${id.take(4).uppercase(Locale.ROOT)}"

    /** The phone was given another name: its folder takes it. */
    suspend fun rename(engine: CloudEngine, set: PhoneSet, label: String) { if (set.label != label) engine.rename(set.folder.id, folderName(label, set.id)) }

    private suspend fun write(engine: CloudEngine, folder: String, card: PhoneCard, at: Long) {
        val bytes = card.json().toString().toByteArray()
        engine.upload(CloudSource("phone.json", bytes.size.toLong(), "application/json", at, { ByteArrayInputStream(bytes) }, source = source(card.id, CARD, at, card.needs)), folder)
    }

    private fun cards(index: CloudIndex, set: PhoneSet) = index.children(set.folder.id).filter { source(it)?.what == CARD }.sortedByDescending { source(it)!!.at }

    /** Writes [card] anew into its set; the one before goes once it's there. */
    suspend fun describe(engine: CloudEngine, set: PhoneSet, card: PhoneCard, at: Long) {
        val old = cards(engine.index, set)
        write(engine, set.folder.id, card, at)
        old.forEach { engine.delete(it.id) }
    }

    internal fun cardNode(index: CloudIndex, set: PhoneSet): CloudNode? = cards(index, set).firstOrNull()

    suspend fun card(engine: CloudEngine, set: PhoneSet): PhoneCard? = cards(engine.index, set).firstOrNull()
        ?.let { node -> runCatching { PhoneCard.read(String(read(engine, node))) }.getOrNull() }

    /** Puts a copy of [kind] with [count] things in it into [set]; it's there only once this returns. */
    suspend fun put(engine: CloudEngine, set: PhoneSet, kind: CopyKind, at: Long, count: Int, bytes: ByteArray): PhoneCopyFile {
        val node = engine.upload(CloudSource("${kind.key} ${stamp(at)} ($count).gz", bytes.size.toLong(), "application/gzip", at, { ByteArrayInputStream(bytes) }, source = source(set.id, kind.key, at, count)), set.folder.id)
        return PhoneCopyFile(node, set.id, kind, at, count)
    }

    suspend fun read(engine: CloudEngine, node: CloudNode): ByteArray = ByteArrayOutputStream().also { engine.download(node, it) }.toByteArray()

    suspend fun keep(engine: CloudEngine, copy: PhoneCopyFile, on: Boolean) = keep(engine, copy.node, on)

    suspend fun keep(engine: CloudEngine, node: CloudNode, on: Boolean) {
        val name = node.name
        if (name.contains(KEPT) == on) return
        engine.rename(node.id, if (on) name.substringBeforeLast('.') + KEPT + "." + name.substringAfterLast('.') else name.replace(KEPT, ""))
    }

    /** Deletes phone [id]'s copies of [kind] beyond the newest [max]; kept ones stay and don't count. Returns how many went. */
    suspend fun tidy(engine: CloudEngine, id: String, kind: CopyKind, max: Int): Int {
        val old = copies(engine.index, id, kind).filterNot { it.kept }.drop(max.coerceAtLeast(1))
        old.forEach { engine.delete(it.node.id) }
        return old.size
    }

    // ---- Apps' install files: in a folder of their own inside the set ------------------------------------------------------

    private const val APPS = "Apps"
    private const val APP = "app/"

    /** "phone:<id>:app/<package>/<version>/<signature>:<when>:<parts>" */
    internal fun appSource(id: String, app: AppEntry, at: Long) = source(id, "$APP${app.pkg}/${app.code}/${app.sign}", at, app.parts)

    /** Phone [id]'s saved apps, newest first. */
    internal fun apps(index: CloudIndex, id: String): List<AppFile> = index.all().mapNotNull { node ->
        source(node)?.takeIf { it.id == id && it.what.startsWith(APP) }?.let { s -> s.what.split('/').takeIf { it.size == 4 }?.let { (_, pkg, code, sign) -> AppFile(node, id, pkg, code.toLongOrNull() ?: 0L, sign, s.at) } }
    }.sortedByDescending { it.at }

    internal suspend fun appsFolder(engine: CloudEngine, set: PhoneSet): String =
        (engine.index.children(set.folder.id).firstOrNull { it.folder && it.name == APPS } ?: engine.makeFolder(set.folder.id, APPS, encrypted = true)).id

    /** Deletes app [pkg]'s files beyond the newest [max]; kept ones stay and don't count. */
    internal suspend fun tidyApp(engine: CloudEngine, id: String, pkg: String, max: Int) =
        apps(engine.index, id).filter { it.pkg == pkg && !it.kept }.drop(max.coerceAtLeast(1)).forEach { engine.delete(it.node.id) }

    /** Deletes the files of [pkgs], all but kept ones. Returns how many went. */
    internal suspend fun dropApps(engine: CloudEngine, id: String, pkgs: Set<String>): Int =
        apps(engine.index, id).filter { it.pkg in pkgs && !it.kept }.onEach { engine.delete(it.node.id) }.size

    /** Deletes a phone's whole set. */
    suspend fun drop(engine: CloudEngine, id: String) { of(engine.index, id)?.let { engine.delete(it.folder.id) } }

    private fun stamp(at: Long) = SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(Date(at))
}
