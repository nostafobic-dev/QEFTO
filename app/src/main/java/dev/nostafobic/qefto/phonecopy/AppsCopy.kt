package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.core.graphics.drawable.toBitmap
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudCrypto
import dev.nostafobic.qefto.cloud.CloudNode
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.files.AppBackup
import dev.nostafobic.qefto.files.InstalledApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.coroutines.coroutineContext

/*
 * 3.0.0 (docs/v3/05-apps.md): the list of this phone's apps, always safe, so a new phone knows what was here and where each
 * came from. The install files themselves are in AppFiles.kt. An app's own data is out of reach without root, and nothing
 * here says otherwise.
 */

/** The stores an app can come back from, by the package that installs for them; their names are names, in every language. */
internal object Stores {
    const val PLAY = "com.android.vending"
    private val names = mapOf(
        PLAY to "Play", "org.fdroid.fdroid" to "F-Droid", "org.fdroid.basic" to "F-Droid", "com.looker.droidify" to "Droid-ify", "com.machiav3.neostore" to "Neo Store",
        "com.aurora.store" to "Aurora Store", "app.accrescent.client" to "Accrescent", "com.sec.android.app.samsungapps" to "Galaxy Store", "com.huawei.appmarket" to "AppGallery",
        "com.xiaomi.mipicks" to "GetApps", "com.xiaomi.market" to "GetApps", "com.heytap.market" to "App Market", "com.oppo.market" to "App Market", "com.vivo.appstore" to "V-Appstore",
        "com.bbk.appstore" to "V-Appstore", "com.amazon.venezia" to "Amazon Appstore", "com.uptodown" to "Uptodown", "cm.aptoide.pt" to "Aptoide", "ru.vk.store" to "RuStore")

    fun name(pkg: String): String? = names[pkg]

    /** The phone makers' own stores: they also bring the apps a phone came with up to date. */
    val makers = setOf("com.sec.android.app.samsungapps", "com.huawei.appmarket", "com.xiaomi.mipicks", "com.xiaomi.market", "com.heytap.market", "com.oppo.market", "com.vivo.appstore", "com.bbk.appstore")

    /** Chrome and Android's web viewer share parts with the system, so a saved file of one doesn't install: always from the store. */
    val only = setOf("com.android.chrome", "com.google.android.webview", "com.google.android.trichromelibrary")
}

/** An app as it's written in the list. */
@Immutable
class AppEntry(val pkg: String, val label: String, val version: String, val code: Long,
    /** The package that installed it, or "" where nobody says. */
    val from: String = "",
    /** It came with the phone, which left it out of the list since (N-456); lists from before still have some. */
    val own: Boolean = false,
    val size: Long = 0L, val parts: Int = 1,
    /** SHA-256 of what it's signed with: a saved file that says something else was changed on the way. */
    val sign: String = "",
    /** Left out on purpose: its name stays in the list, its file isn't kept, and a new phone doesn't ask for it. */
    val out: Boolean = false,
    /** When it was first missed on the phone, 0 while it's there. Something deleted on the phone stays in the copy. */
    val gone: Long = 0L,
    /** A small picture, for a phone that doesn't have the app. */
    val icon: ByteArray? = null) {
    /** Somebody gives it back: a store, or the next phone itself. */
    val returns: Boolean get() = own || Stores.name(from) != null

    fun with(out: Boolean = this.out, gone: Long = this.gone, icon: ByteArray? = this.icon) = AppEntry(pkg, label, version, code, from, own, size, parts, sign, out, gone, icon)

    override fun equals(other: Any?) = other is AppEntry && pkg == other.pkg && label == other.label && version == other.version && code == other.code && from == other.from && own == other.own &&
        size == other.size && parts == other.parts && sign == other.sign && out == other.out && gone == other.gone && icon.contentEquals(other.icon)
    override fun hashCode() = pkg.hashCode() * 31 + code.hashCode()
}

/** The list as it's written: gzipped JSON, the same bytes for the same apps. */
internal object AppsFile {
    fun pack(apps: List<AppEntry>): ByteArray = zipped(JSONObject().put("v", 1).put("apps", JSONArray(apps.sortedBy { it.pkg }.map { a ->
        JSONObject().put("p", a.pkg).put("n", a.label).put("v", a.version).put("c", a.code).put("f", a.from).put("s", a.size).put("k", a.parts).put("h", a.sign)
            .also { o -> if (a.own) o.put("own", true); if (a.out) o.put("out", true); if (a.gone > 0) o.put("gone", a.gone); a.icon?.let { o.put("i", Base64.getEncoder().encodeToString(it)) } }
    })).toString())

    fun read(bytes: ByteArray): List<AppEntry> = JSONObject(unzipped(bytes)).getJSONArray("apps").let { all ->
        (0 until all.length()).map { all.getJSONObject(it) }.map { o ->
            AppEntry(o.getString("p"), o.optString("n"), o.optString("v"), o.optLong("c"), o.optString("f"), o.optBoolean("own"), o.optLong("s"), o.optInt("k", 1), o.optString("h"),
                o.optBoolean("out"), o.optLong("gone"), o.optString("i").takeIf { it.isNotEmpty() }?.let { Base64.getDecoder().decode(it) })
        }
    }

    /** What's on the phone now, and what the list before knew that isn't any more. */
    fun merged(before: List<AppEntry>, now: List<AppEntry>, at: Long, own: Set<String> = emptySet()): List<AppEntry> {
        val here = now.mapTo(HashSet()) { it.pkg }
        // Those that came with the phone aren't gone: they were only listed until now.
        return now + before.filter { it.pkg !in here && it.pkg !in own && !it.own }.map { if (it.gone > 0) it else it.with(gone = at) }
    }
}

/** An app's install file in the cloud. [code]: its version, [sign]: who signed it, as it was when it was saved. */
@Immutable
data class AppFile(val node: CloudNode, val phone: String, val pkg: String, val code: Long, val sign: String, val at: Long) {
    val kept: Boolean get() = node.name.contains(PhoneSets.KEPT)
    /** Its name and version as its file says them, for an app the list doesn't know. */
    val label: String get() = node.name.replace(PhoneSets.KEPT, "").substringBeforeLast('.').substringBeforeLast('-').replace('_', ' ')
    val version: String get() = node.name.replace(PhoneSets.KEPT, "").substringBeforeLast('.').substringAfterLast('-', "")
}

/**
 * How one app stands: on the phone ([app]) or only in the copy, with its files. [fresh]: it came after the last list, which the
 * next one settles.
 */
@Immutable
data class AppState(val entry: AppEntry, val app: InstalledApp?, val files: List<AppFile> = emptyList(), val listed: Boolean = false, val out: Boolean = false) {
    val pkg: String get() = entry.pkg
    val fresh: Boolean get() = app != null && !listed
    /** It can come back: it's in the list that arrived, and a store or its own file gives it back. */
    val safe: Boolean get() = (listed || app == null) && (entry.returns || files.isNotEmpty())
    /** Only its own file brings it back, and there is none. */
    val missing: Boolean get() = app != null && !entry.returns && files.isEmpty()
}

/** The phone's apps as a copy. Their names never go into the log. */
internal object AppsCopy : CopySource {
    override val kind = CopyKind.Apps
    override fun allowed(context: Context) = true
    override suspend fun count(context: Context): Int? = runCatching { here(context).size }.getOrNull()

    override suspend fun take(context: Context, before: suspend () -> ByteArray?): Taken {
        val old = before()?.let { AppsFile.read(it) }.orEmpty()
        val now = listed(context)
        // In the order of their names, so that two looks at the same apps are the same bytes.
        val all = AppsFile.merged(old, now, System.currentTimeMillis(), own)
        known = all.associateBy { it.pkg }
        // What came is counted where it arrives: with its file ([AppFiles]).
        return Taken(now.size, AppsFile.pack(all))
    }

    /** The apps on the phone as the list has them, with their pictures. */
    internal suspend fun listed(context: Context): List<AppEntry> {
        val out = SwitchBook.get(context).appsOut
        return here(context).map { (app, entry) -> coroutineContext.ensureActive(); entry.with(out = entry.pkg in out, icon = picture(context, app)) }
    }

    /** The newest list, as far as it was read since Qefto started: names and pictures of apps that are only in the copy. */
    @Volatile internal var known: Map<String, AppEntry> = emptyMap()

    /** Reads the newest list from the cloud for [known]; false where there's none or it can't be reached now. */
    internal suspend fun remember(context: Context): Boolean = withContext(Dispatchers.IO) {
        val id = SwitchBook.get(context).id
        runCatching {
            val (cloud, copy) = CloudAccounts.all(context).map { Cloud.of(context, it) }.mapNotNull { c -> c.knownIndex()?.let { PhoneSets.copies(it, id, CopyKind.Apps).firstOrNull() }?.let { c to it } }.maxByOrNull { it.second.at } ?: return@withContext false
            known = AppsFile.read(PhoneSets.read(cloud.engine ?: return@withContext false, copy.node)).associateBy { it.pkg }
        }.isSuccess
    }

    /**
     * The apps with an icon and the keyboards (many have none), without the ones that came with the phone ([own]) and without Qefto
     * itself: it's what brings the others back.
     */
    internal suspend fun here(context: Context): List<Pair<InstalledApp, AppEntry>> = withContext(Dispatchers.IO) {
        val all = AppBackup.apps(context, system = false, keyboards = true).filter { it.pkg != context.packageName }.mapNotNull { app -> runCatching { app to entries.getOrPut(app.info.sourceDir) { entry(context, app) } }.getOrNull() }
        val (phones, mine) = all.partition { it.second.own }
        own = phones.mapTo(HashSet()) { it.first.pkg }
        mine
    }
    /** The apps that came with the phone, as the last look found them: they're in no list and no count, and no file of theirs is saved (N-456). */
    @Volatile internal var own: Set<String> = emptySet()
        private set

    /** What was read of an app, by where its file is: that changes with every update, so each is read once. */
    private val entries = java.util.concurrent.ConcurrentHashMap<String, AppEntry>()

    private fun entry(context: Context, app: InstalledApp): AppEntry {
        val pm = context.packageManager
        val info = pm.getPackageInfo(app.pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        val from = runCatching { pm.getInstallSourceInfo(app.pkg).installingPackageName }.getOrNull().orEmpty()
        val sign = signature(info)
        // Makers also put apps of their own where a user's apps are, so that they can be deleted (ColorOS's Recorder): without
        // Android's mark for the phone's own, but signed by who signed those that have it, and from no other store.
        val makers = (Stores.name(from) == null || from in Stores.makers) && sign.isNotEmpty() && sign in phones(pm)
        return AppEntry(app.pkg, app.label, app.version, info.longVersionCode, from,
            own = app.info.flags and ApplicationInfo.FLAG_SYSTEM != 0 || makers, size = app.size, parts = 1 + app.info.splitSourceDirs.orEmpty().size, sign = sign)
    }

    /** Who signed the apps on the phone's own part of the storage, as far as Qefto sees them: read once. */
    private fun phones(pm: PackageManager): Set<String> = signers ?: runCatching {
        pm.getInstalledPackages(PackageManager.GET_SIGNING_CERTIFICATES).filter { it.applicationInfo?.let { a -> a.flags and ApplicationInfo.FLAG_SYSTEM != 0 } == true }.mapTo(HashSet()) { signature(it) } - ""
    }.getOrDefault(emptySet()).also { signers = it }
    @Volatile private var signers: Set<String>? = null

    internal fun forgetForTest() { entries.clear(); signers = null; own = emptySet(); known = emptyMap() }

    /** Who signed it, in 32 letters; an app signed by several is all of them. */
    internal fun signature(info: android.content.pm.PackageInfo): String {
        val all = info.signingInfo?.apkContentsSigners.orEmpty().map { it.toByteArray() }
        if (all.isEmpty()) return ""
        val each = all.map { CloudCrypto.sha256().digest(it).joinToString("") { b -> "%02x".format(b) } }.sorted()
        return (if (each.size == 1) each[0] else CloudCrypto.sha256().digest(each.joinToString("").toByteArray()).joinToString("") { b -> "%02x".format(b) }).take(32)
    }

    private fun picture(context: Context, app: InstalledApp): ByteArray? = runCatching {
        val small = app.info.loadIcon(context.packageManager).toBitmap(PICTURE, PICTURE)
        ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it) }.toByteArray().takeIf { it.isNotEmpty() }
    }.getOrNull()
    private const val PICTURE = 96

    /** Every app of this phone and of its copy, by name: what Home counts and the Apps tab shows. [saved]: this phone's files, in every account. */
    internal fun standing(here: List<Pair<InstalledApp, AppEntry>>, saved: List<AppFile>, book: SwitchState, known: Map<String, AppEntry> = this.known): List<AppState> {
        val files = saved.filter { it.pkg !in own }.groupBy { it.pkg }.mapValues { (_, all) -> all.sortedByDescending { it.at } }
        val last = book.kinds[CopyKind.Apps]?.at ?: 0L
        val now = here.map { (app, entry) -> AppState(entry, app, files[app.pkg].orEmpty(), listed = last > 0 && app.installed <= last, out = app.pkg in book.appsOut) }
        val on = here.mapTo(HashSet()) { it.first.pkg }
        // Gone from the phone, but its file is still there.
        val gone = files.filterKeys { it !in on }.map { (pkg, all) -> AppState(known[pkg] ?: AppEntry(pkg, all[0].label, all[0].version, all[0].code, sign = all[0].sign, gone = all[0].at), null, all) }
        return (now + gone).sortedBy { it.entry.label.lowercase() }
    }
}
