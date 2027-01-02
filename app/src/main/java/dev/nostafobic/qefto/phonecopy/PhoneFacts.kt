package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.MediaStore
import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.BackgroundSteps
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudPhase
import dev.nostafobic.qefto.cloud.TelegramLimits
import dev.nostafobic.qefto.cloud.backedUpAnywhere
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.files.PhoneFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/** A folder on the phone worth keeping: how many files it has, how many of them are in the cloud, and whether its backup is on. */
@Immutable
data class FolderFact(val path: String, val name: String, val files: Int, val safe: Int, val on: Boolean,
    /** Files still on their way that aren't photos or videos: those are counted with the photos. */
    val others: Int = 0) {
    val done: Boolean get() = on && safe >= files
    /**
     * Backed up, and everything in it that isn't a photo has arrived. That's when it counts as safe, on Home and in the checkup
     * alike (N-456): a photo that still waits is counted once, with the photos.
     */
    val kept: Boolean get() = on && others == 0
    /** WhatsApp's own folder, with its chat backup in it. */
    val whatsapp: Boolean get() = PhoneFacts.WHATSAPPS.any { path.endsWith(it) }
}

/** What takes the room in the cloud. */
enum class Kept(private val called: String) {
    Videos(msg("Videos")), Photos(msg("Photos")), Others(msg("Other files")), Apps(msg("Apps"));

    val title: String get() = tr(called)
}

/** What a look at the phone found: the plain [facts] Home speaks from, and what the pop-ups show. */
@Immutable
data class Known(val facts: Facts, val folders: List<FolderFact> = emptyList(), val sets: List<PhoneSet> = emptyList(),
    /** Photos and videos by where they are: Camera, Screenshots, Download, the rest. */
    val photos: List<Pair<String, Int>> = emptyList(),
    /** Photos and videos in no folder that's backed up: backing up now doesn't help them. */
    val outside: Int = 0,
    /** Whether Android lets Qefto look at the phone's files at all. */
    val files: Boolean = true,
    val whatsapp: WhatsAppFact? = null,
    /** The phone's apps and those only in its copy, by name. */
    val apps: List<AppState> = emptyList(),
    /** WhatsApp is on this phone: the checkup has a question of its own for it, and its folder is counted there. */
    val hasWhatsApp: Boolean = false,
    /** How much room the copies take in the cloud, by what they are. */
    val kept: Map<Kept, Long> = emptyMap()) {
    /** The folders that count, on Home and in the checkup. */
    val counted: List<FolderFact> get() = folders.filterNot { it.whatsapp && hasWhatsApp }
}

/**
 * Looks at the phone and its cloud and says what's there (docs/v3/02-switch-home.md). It reads names, sizes and counts only,
 * on this phone, and nothing of it is logged.
 */
object PhoneFacts {
    private val state = MutableStateFlow<Known?>(null)
    /** The last look; null before the first. */
    val known: StateFlow<Known?> = state.asStateFlow()
    private val one = Mutex()

    /** [tell] hears how far the look is: of a piece, how many are compared, of how many, and how many of them are safe. */
    suspend fun look(context: Context, now: Long = System.currentTimeMillis(), tell: (Piece, Int, Int, Int) -> Unit = { _, _, _, _ -> }): Known = one.withLock {
        withContext(Dispatchers.IO) { gather(context.applicationContext, now, tell) }.also { state.value = it }
    }

    /** Folders people would miss, as Cloud › Backup suggests them, and WhatsApp's whole folder: its backup file is in it. */
    internal fun worth(): List<File> {
        val whatsapp = WHATSAPPS.map { File(PhoneFiles.root, it) }
        return (CameraBackup.suggestions().filterNot { s -> whatsapp.any { s.path.startsWith(it.path + "/") } } + whatsapp).filter { it.isDirectory }
    }

    internal val WHATSAPPS = listOf("Android/media/com.whatsapp/WhatsApp", "Android/media/com.whatsapp.w4b/WhatsApp Business")

    private suspend fun gather(context: Context, now: Long, tell: (Piece, Int, Int, Int) -> Unit): Known {
        EmergencyBook.get(context)
        val book = SwitchBook.get(context)
        val settings = CameraBackup.settings(context)
        val clouds = CloudAccounts.all(context).map { Cloud.of(context, it) }
        val own = Cloud.of(context, SwitchBook.account(context, book))
        val phase = own.phase.value
        val telegram = own.engine != null || own.knownIndex() != null && phase !is CloudPhase.SignedOut && phase !is CloudPhase.Off
        val done = backedUpAnywhere(clouds)
        val files = PhoneFiles.granted
        // ---- Photos and videos, wherever they are on the phone
        val chosen = settings.folders.map(::File).sortedByDescending { it.path.length }
        var photos = 0; var safePhotos = 0; var outside = 0
        val places = LinkedHashMap<String, Int>()
        val media = if (files) media(context) else emptyList()
        for (path in media) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val file = File(path)
            val folder = chosen.firstOrNull { path.startsWith(it.path + "/") }
            photos++
            if (folder == null) outside++ else if (CameraBackup.folderKey(folder, file) in done) safePhotos++
            if (photos % 50 == 0) tell(Piece.Photos, photos, media.size, safePhotos)
            val place = when { "/DCIM/Camera/" in path -> CAMERA; "/Screenshots/" in path -> SCREENSHOTS; "/Download/" in path -> DOWNLOADS; else -> REST }
            places[place] = (places[place] ?: 0) + 1
        }
        tell(Piece.Photos, photos, media.size, safePhotos)
        // ---- Folders: each file counts once, for the deepest of them it's in
        val candidates = (chosen + worth()).filter { it.isDirectory }.distinctBy { it.path }
        val seen = media.toHashSet()
        tell(Piece.Folders, 0, if (files) candidates.size else 0, 0)
        val folders = (if (files) candidates else emptyList()).mapIndexedNotNull { i, folder ->
            kotlin.coroutines.coroutineContext.ensureActive()
            tell(Piece.Folders, i + 1, candidates.size, 0)
            val on = settings.folders.any { it == folder.path }
            // Inside one that's backed up already: it goes with that one.
            if (!on && chosen.any { folder.path.startsWith(it.path + "/") }) return@mapIndexedNotNull null
            val deeper = candidates.filter { it.path != folder.path && it.path.startsWith(folder.path + "/") && !on }
            val inside = CameraBackup.walk(folder).filter { f -> deeper.none { f.path.startsWith(it.path + "/") } }
            if (inside.isEmpty()) null else {
                val waiting = if (on) inside.filterNot { CameraBackup.folderKey(folder, it) in done } else inside
                FolderFact(folder.path, folder.name, inside.size, inside.size - waiting.size, on, others = if (on) waiting.count { it.path !in seen } else 0)
            }
        }.sortedWith(compareBy({ it.kept }, { it.name.lowercase() }))
        val hasWhatsApp = CheckRun.hasWhatsApp(context)
        val counted = folders.filterNot { it.whatsapp && hasWhatsApp }
        // WhatsApp writes its chats into files of its own, a new one each night; the newest is the one that matters.
        val whatsapp = if (!files) null else WHATSAPPS.map { File(PhoneFiles.root, it) }.filter { it.isDirectory }.map { folder ->
            val backup = File(folder, "Databases").listFiles().orEmpty().filter { it.isFile && it.name.startsWith("msgstore") && ".crypt" in it.name }.maxByOrNull { it.lastModified() }
            val over = chosen.firstOrNull { folder.path == it.path || folder.path.startsWith(it.path + "/") }
            WhatsAppFact(backup?.lastModified() ?: 0L, over != null, backup != null && over != null && CameraBackup.folderKey(over, backup) in done)
        }.let { all -> all.firstOrNull { !it.safe } ?: all.firstOrNull() ?: WhatsAppFact(0L, on = true, safe = false) }
        // ---- Switch's own
        fun of(kind: CopyKind, total: Int?): PieceFacts {
            val has = book.kinds[kind]
            val count = has?.count ?: 0
            return PieceFacts(total = if (has != null) count else total ?: 0, safe = count, on = kind in book.on, last = has?.at ?: 0L)
        }
        val counts = PhoneCopy.sources.filter { it.kind != CopyKind.Apps }.associate { it.kind to runCatching { it.count(context) }.getOrNull() }
        val apps = AppsCopy.standing(runCatching { AppsCopy.here(context) }.getOrDefault(emptyList()), AppFiles.saved(context, book.id), book)
        val index = own.knownIndex()
        val kept = LinkedHashMap<Kept, Long>()
        for (c in clouds) for (n in c.knownIndex()?.all().orEmpty()) kindOf(n, book.id)?.let { kept[it] = (kept[it] ?: 0L) + n.size }
        val waiting = (photos - safePhotos).coerceAtLeast(0)
        val lastRun = maxOf(book.lastRun, 0L)
        val hold = when {
            lastRun > 0 && now - lastRun > TimeUnit.DAYS.toMillis(Standing.OLD_DAYS) && !BackgroundSteps.unrestricted(context) -> Hold.Stopped
            dev.nostafobic.qefto.cloud.BackupHolds.load(context).values.any { !it.released } -> Hold.Paused
            TelegramLimits.holds(upload = true, now = now) -> Hold.Slow
            waiting > 0 && settings.active && settings.wifiOnly && !unmetered(context) -> Hold.Wifi
            else -> Hold.None
        }
        val yesterday = SwitchBook.week(book, now).lastOrNull { !it.second.ran && it.second.why.isNotEmpty() && now - it.first < TimeUnit.HOURS.toMillis(30) }?.second?.why
        val facts = Facts(now, book.setUp, telegram, mapOf(
            Piece.Photos to PieceFacts(photos, safePhotos, on = true, last = if (files) now else 0L),
            Piece.Folders to PieceFacts(counted.size, counted.count { it.kept }, on = true, last = if (files) now else 0L),
            Piece.Contacts to of(CopyKind.Contacts, counts[CopyKind.Contacts]), Piece.Calls to of(CopyKind.Calls, counts[CopyKind.Calls]),
            Piece.Messages to of(CopyKind.Messages, counts[CopyKind.Messages]), Piece.Apps to appFacts(apps, book),
        ), book.out, lastRun, missed = yesterday.takeIf { now - lastRun > TimeUnit.HOURS.toMillis(20) }, hold, waiting, bytes = kept.values.sum(),
            redo = PhoneCopy.redo(context, book), apart = apps.count { it.out && it.missing }, offline = !online(context),
            cannot = CopyKind.entries.filter { k -> PhoneCopy.sources.none { it.kind == k } }.mapTo(HashSet()) { it.piece })
        return Known(facts, folders, index?.let { PhoneSets.all(it) }.orEmpty(), places.toList(), outside, files, whatsapp, apps, hasWhatsApp, kept)
    }

    /**
     * The apps as Home counts them: one is safe once the list with it has arrived and a store or its own file brings it back. One
     * that came after the last list waits for the next, as a call does; one left out on purpose is named apart ([Facts.apart]).
     */
    internal fun appFacts(apps: List<AppState>, book: SwitchState): PieceFacts {
        val last = book.kinds[CopyKind.Apps]?.at ?: 0L
        val some = apps.filter { it.app != null && !(it.out && it.missing) && (last == 0L || !it.fresh) }
        return PieceFacts(some.size, some.count { it.safe }, on = CopyKind.Apps in book.on, last = last)
    }

    /** What [node] is of this phone's ([id]) copies and the folders' backup, or null where it's neither. */
    internal fun kindOf(node: dev.nostafobic.qefto.cloud.CloudNode, id: String): Kept? {
        val from = node.source ?: return null
        return when {
            node.folder -> null
            from.startsWith("phone:$id:") -> if (from.startsWith("phone:$id:app/")) Kept.Apps else Kept.Others
            !from.startsWith("dir:") && !from.startsWith("cam:") -> null
            node.kind == dev.nostafobic.qefto.cloud.CloudNode.Kind.Video -> Kept.Videos
            node.kind == dev.nostafobic.qefto.cloud.CloudNode.Kind.Image -> Kept.Photos
            else -> Kept.Others
        }
    }

    /** Where photos are, said in the pop-up. */
    internal val CAMERA = msg("Camera")
    internal val SCREENSHOTS = msg("Screenshots")
    internal val DOWNLOADS = msg("Downloads folder")
    internal val REST = msg("Other places")

    /** The paths of every photo and video on the phone. */
    private fun media(context: Context): List<String> {
        val out = ArrayList<String>()
        for (from in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) runCatching {
            @Suppress("DEPRECATION")
            context.contentResolver.query(from, arrayOf(MediaStore.MediaColumns.DATA), "${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.SIZE} > 0", null, null)?.use { c -> while (c.moveToNext()) c.getString(0)?.let { out += it } }
        }
        return out
    }

    internal fun unmetered(context: Context): Boolean {
        val network = context.getSystemService(ConnectivityManager::class.java)
        return network?.getNetworkCapabilities(network.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    /** Whether there's internet at all now. */
    internal fun online(context: Context): Boolean = context.getSystemService(ConnectivityManager::class.java).let { it?.getNetworkCapabilities(it.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }

    internal fun setForTest(known: Known?) { state.value = known }
}
