package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.nostafobic.qefto.GroupLabel
import dev.nostafobic.qefto.LocalCardSpot
import dev.nostafobic.qefto.PICK_MS
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.SelectionBar
import dev.nostafobic.qefto.SelectionKey
import dev.nostafobic.qefto.SelectionTop
import dev.nostafobic.qefto.cardItems
import dev.nostafobic.qefto.cardRow
import dev.nostafobic.qefto.cardSkeleton
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.design.ButtonEase
import dev.nostafobic.qefto.design.ButtonKind
import dev.nostafobic.qefto.design.ButtonRow
import dev.nostafobic.qefto.design.EmptyState
import dev.nostafobic.qefto.design.FadeInImage
import dev.nostafobic.qefto.design.GlassButton
import dev.nostafobic.qefto.design.GlassDialog
import dev.nostafobic.qefto.design.GlassDivider
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.GlassProgress
import dev.nostafobic.qefto.design.GlassSegmented
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.Note
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoIcon
import dev.nostafobic.qefto.design.QeftoRadius
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.ToastState
import dev.nostafobic.qefto.design.ToggleRow
import dev.nostafobic.qefto.design.WordsAndButton
import dev.nostafobic.qefto.design.dayText
import dev.nostafobic.qefto.design.num
import dev.nostafobic.qefto.design.qeftoCombinedClickable
import dev.nostafobic.qefto.design.told
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.files.ApkInstaller
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.LocalShellBars
import dev.nostafobic.qefto.ui.shell.QeftoLazyPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which apps the tab shows. */
internal enum class AppsShown { All, Open, Alone }

/**
 * Switch › Apps (docs/v3/05-apps.md): every app with how it stands, and the ones only the copy still has. What can't be reached
 * is said on top, not in small print.
 */
@Composable
internal fun AppsPage(known: Known?, book: SwitchState, open: (String) -> Unit, first: AppsShown = AppsShown.All) {
    val context = LocalContext.current
    val toast = LocalToast.current
    var shown by rememberSaveable { mutableStateOf(first) }
    var levels by rememberSaveable { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val picked = remember { mutableStateListOf<String>() }
    val back by AppsBack.current.collectAsState()
    val saving by AppFiles.now.collectAsState()
    val apps = known?.apps.orEmpty()
    // Names and pictures of what's only in the copy are in its list: read once, when there's something to name.
    var read by remember { mutableStateOf(0) }
    LaunchedEffect(apps.any { it.app == null && it.entry.icon == null }) { if (apps.any { it.app == null && it.entry.icon == null } && AppsCopy.remember(context)) read++ }
    val all = remember(apps, read) { apps.map { a -> if (a.app == null) AppsCopy.known[a.pkg]?.let { a.copy(entry = it) } ?: a else a } }
    val (here, gone) = remember(all) { all.partition { it.app != null } }
    val list = remember(here, shown) { when (shown) { AppsShown.All -> here; AppsShown.Open -> here.filter { !it.safe && !it.out }; AppsShown.Alone -> here.filter { !it.entry.returns } } }
    val rest = if (shown == AppsShown.Open) emptyList() else if (shown == AppsShown.Alone) gone.filter { !it.entry.returns } else gone
    AppsPicked(picked, all.filter { it.pkg in picked.toSet() }, list + rest, toast)
    BackHandler(picked.isNotEmpty()) { picked.clear() }
    QeftoLazyPage {
        item(key = "title") { LargeTitle(tr("Apps")) }
        if (!book.setUp) { item(key = "none") { GlassPanel { ThingRow(tr("Nothing is kept yet."), { Well(R.drawable.ic_apps) }) { GlassButton(tr("Set up"), { open(Inner.SETUP) }, kind = ButtonKind.Primary) } } }; return@QeftoLazyPage }
        item(key = "reach") {
            GlassPanel {
                ThingRow(tr("Apps only"), { Well(R.drawable.ic_info) }, { Note(tr("Their own data, such as logins and chats, needs root.")) }, { levels = true })
                GlassDivider()
                ToggleRow(tr("Keep my apps"), tr("The list every day. Each app's file once, and again when it changed."), CopyKind.Apps in book.on, { on ->
                    SwitchBook.update(context) { s -> s.copy(on = if (on) s.on + CopyKind.Apps else s.on - CopyKind.Apps, out = if (on) s.out - Piece.Apps else s.out) }
                    if (on) copyNow(context, toast)
                })
                saving?.let { Note(tr("Saving {}, {} of {}", it.name, count(it.index + 1), count(it.count))); GlassProgress(if (it.bytes > 0) it.before / it.bytes.toFloat() else null, Modifier.fillMaxWidth()) }
            }
        }
        if (known == null) { cardSkeleton(6); return@QeftoLazyPage }
        item(key = "shown") { GlassSegmented(listOf(AppsShown.All to tr("All"), AppsShown.Open to tr("Not saved"), AppsShown.Alone to tr("Not from a store")), shown, { shown = it }, Modifier.fillMaxWidth()) }
        if (list.isEmpty() && rest.isEmpty()) item(key = "empty") {
            EmptyState(R.drawable.ic_check, if (shown == AppsShown.Alone) tr("Every app is from a store") else tr("Every app is saved"), if (shown == AppsShown.Alone) tr("Each of them comes back from where it came.") else tr("Or its store gives it back."))
        }
        val row: @Composable (AppState) -> Unit = { a ->
            AppLine(a, picked.isNotEmpty(), a.pkg in picked, hold = { if (a.pkg in picked) picked -= a.pkg else picked += a.pkg },
                save = { saveApps(context, toast, listOf(a)) }, bring = { AppsBack.start(context, backs(context, listOf(a))) }) {
                if (picked.isEmpty()) sheet = a.pkg else if (a.pkg in picked) picked -= a.pkg else picked += a.pkg
            }
        }
        if (list.isNotEmpty()) cardItems(list, key = { it.pkg }) { row(it) }
        if (rest.isNotEmpty()) {
            item(key = "gone") { GroupLabel(tr("Not on this phone any more")) }
            cardItems(rest, key = { it.pkg }) { row(it) }
        }
    }
    if (levels) LevelsSheet { levels = false }
    sheet?.let { pkg -> all.firstOrNull { it.pkg == pkg }?.let { AppSheet(it, book) { sheet = null } } }
    if (back != null) BackSheet { AppsBack.stop() }
}

/** What one app's line says, and its mark. */
internal fun standing(a: AppState): Pair<Mark, String> {
    val store = Stores.name(a.entry.from)
    val day = a.files.firstOrNull()?.let { savedDay(it.at) }
    return when {
        a.app == null -> Mark.Safe to (if (day != null) tr("Saved {}", day) else tr("On the list"))
        a.out -> Mark.Out to tr("Left out")
        !a.safe -> Mark.Not to when { a.missing -> tr("Not saved · not from a store"); store != null -> tr("Not on the list yet · from {}", store); else -> tr("Not on the list yet") }
        day != null -> Mark.Safe to (if (store != null) tr("Saved {} · from {}", day, store) else tr("Saved {} · not from a store", day))
        store != null -> Mark.Safe to tr("On the list · from {}", store)
        else -> Mark.Safe to tr("On the list · came with the phone")
    }
}

/** "today", "yesterday", "Dec 12, 2026". */
private fun savedDay(at: Long, now: Long = System.currentTimeMillis()): String {
    fun day(t: Long) = (t + java.util.TimeZone.getDefault().getOffset(t)).floorDiv(86_400_000L)
    return when (day(now) - day(at)) { 0L -> tr("today"); 1L -> tr("yesterday"); else -> dayText(at) }
}

internal fun saveApps(context: Context, toast: ToastState, apps: List<AppState>) = AppFiles.save(context, apps.map { it.pkg }).let { now ->
    toast.show(if (!now) tr("It starts as soon as there's Wi-Fi") else if (apps.size == 1) tr("Saving {}", apps[0].entry.label) else tr("Saving {} apps", count(apps.size)))
}

internal fun backs(context: Context, apps: List<AppState>) = apps.map { AppsBack.One(it.entry, AppsBack.way(context, it.entry, it.files)) }

/** An app's own picture: from the phone, or the small one in the list. */
@Composable
internal fun AppFace(entry: AppEntry, app: dev.nostafobic.qefto.files.InstalledApp?, size: Dp = 40.dp) {
    if (app != null) { AppPicture(app, size); return }
    val picture by produceState<Bitmap?>(null, entry.icon) { value = entry.icon?.let { withContext(Dispatchers.Default) { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } } }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) { val p = picture; if (p != null) FadeInImage(p, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) else QeftoIcon(R.drawable.ic_apps, null, size = size / 2, tint = QeftoColors.Muted) }
}

/** One app in the list: hold to choose several. Its button is there only where something is to be done. */
@Composable
private fun AppLine(a: AppState, selecting: Boolean, selected: Boolean, hold: () -> Unit, save: () -> Unit, bring: () -> Unit, tap: () -> Unit) {
    val spot = LocalCardSpot.current
    val shape = spot?.shape ?: RoundedCornerShape(QeftoRadius.tile)
    val pick by animateFloatAsState(if (selecting && selected) 1f else 0f, tween(PICK_MS, easing = ButtonEase), label = "Pick")
    val (mark, words) = standing(a)
    val name = a.entry.label
    Box(Modifier.fillMaxWidth().cardRow(spot, picked = selected)) {
        WordsAndButton(170.sp, QeftoSpace.xs, {
            Row(Modifier.fillMaxWidth().qeftoCombinedClickable(label = if (!selecting) "$name: $words" else if (selected) tr("{}, selected", name) else tr("{}, not selected", name), longLabel = tr("Select"), shape = shape, onLongClick = hold, onClick = tap)
                .heightIn(min = 64.dp).padding(horizontal = QeftoSpace.m, vertical = QeftoSpace.s), horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp)) {
                    AppFace(a.entry, a.app)
                    if (selecting) {
                        Box(Modifier.align(Alignment.TopEnd).size(18.dp).border(1.5.dp, Qefto.palette.ink, CircleShape).background(Qefto.palette.background, CircleShape))
                        Box(Modifier.align(Alignment.TopEnd).size(18.dp).graphicsLayer { scaleX = pick; scaleY = pick }.background(QeftoColors.Accent, CircleShape), contentAlignment = Alignment.Center) { QeftoIcon(R.drawable.ic_check, null, size = 12.dp, tint = QeftoColors.OnAccent) }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) { QeftoText(name, style = Qefto.type.headline, maxLines = 2); Marked(mark, words) }
                if (!selecting && a.app != null && (!a.missing || a.out)) QeftoIcon(R.drawable.ic_chevron, null, size = 18.dp, tint = QeftoColors.Muted)
            }
        }) {
            if (!selecting) {
                val side = Modifier.padding(end = QeftoSpace.m, bottom = QeftoSpace.xs, top = QeftoSpace.xs)
                if (a.app == null) GlassButton(tr("Install"), bring, side.semantics { contentDescription = tr("Install {}", name) }, kind = ButtonKind.Chip)
                else if (a.missing && !a.out) GlassButton(tr("Save"), save, side.semantics { contentDescription = tr("Save {}", name) }, kind = ButtonKind.Chip)
            }
        }
    }
}

/** While apps are chosen, their actions take the tab bar's place, as in Files. */
@Composable
private fun AppsPicked(picked: androidx.compose.runtime.snapshots.SnapshotStateList<String>, some: List<AppState>, shown: List<AppState>, toast: ToastState) {
    val context = LocalContext.current
    val bars = LocalShellBars.current
    val now by rememberUpdatedState(some)
    val all by rememberUpdatedState(shown)
    val choosing = picked.isNotEmpty()
    DisposableEffect(choosing) {
        if (choosing) {
            bars.top = { SelectionTop(now.size, now.sumOf { it.entry.size }, now.size == all.size, close = { picked.clear() }, toggleAll = { if (now.size == all.size) picked.clear() else { picked.clear(); picked.addAll(all.map { it.pkg }) } }) }
            bars.bottom = {
                val gone = now.filter { it.app == null }; val here = now.filter { it.app != null }
                SelectionBar(true, listOfNotNull(
                    SelectionKey(R.drawable.ic_cloud_upload, tr("Save now")) { saveApps(context, toast, here.filter { !it.entry.own }); picked.clear() }.takeIf { here.any { !it.entry.own } },
                    SelectionKey(R.drawable.ic_download, tr("Install")) { AppsBack.start(context, backs(context, gone)); picked.clear() }.takeIf { gone.isNotEmpty() },
                    SelectionKey(R.drawable.ic_close, tr("Leave out")) { leaveOut(context, here.map { it.pkg }, true); toast.show(leftOut(here)); picked.clear() }.takeIf { here.isNotEmpty() },
                ))
            }
        }
        val leave = bars.leaving(choosing)
        onDispose { leave() }
    }
}

private fun leftOut(apps: List<AppState>) = if (apps.size == 1) tr("{} is left out: its name stays on the list, its file isn't kept.", apps[0].entry.label) else tr("{} apps are left out: their names stay on the list, their files aren't kept.", count(apps.size))

private fun leaveOut(context: Context, pkgs: List<String>, out: Boolean) = SwitchBook.update(context) { s -> s.copy(appsOut = if (out) s.appsOut + pkgs else s.appsOut - pkgs.toSet(), filesLeft = -1) }

/** One app: how it stands, its copies, and what can be done with it. */
@Composable
internal fun AppSheet(a: AppState, book: SwitchState, close: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf(false) }
    val newest = a.files.any { it.code == a.entry.code }
    /** Changes a copy where it is: this phone's may be in two accounts. */
    fun change(file: AppFile, then: () -> Unit = {}, what: suspend (dev.nostafobic.qefto.cloud.CloudEngine) -> Unit) = scope.launch {
        val cloud = CloudAccounts.all(context).map { Cloud.of(context, it) }.firstOrNull { it.knownIndex()?.get(file.node.id) != null }
        runCatching { what(cloud?.engine ?: error("")); cloud.changed() }.onSuccess { then() }.onFailure { toast.show(tr("Couldn't change it. Check the internet and try again."), error = true) }
    }
    GlassDialog(close, a.entry.label, actions = {
        if (a.app == null) {
            GlassButton(tr("Install"), { close(); AppsBack.start(context, backs(context, listOf(a))) }, icon = R.drawable.ic_download, kind = ButtonKind.Primary)
            GlassButton(tr("Delete its copies"), { deleting = true }, kind = ButtonKind.Danger)
        } else {
            if (!newest && !a.entry.own && a.pkg !in Stores.only && !a.out) GlassButton(tr("Save now"), { close(); saveApps(context, toast, listOf(a)) }, icon = R.drawable.ic_cloud_upload, kind = if (a.missing) ButtonKind.Primary else ButtonKind.Secondary)
            if (a.out) GlassButton(tr("Count it again"), { leaveOut(context, listOf(a.pkg), false); close() })
            else GlassButton(tr("Leave this app out"), { leaveOut(context, listOf(a.pkg), true); close(); toast.show(leftOut(listOf(a))) }, kind = ButtonKind.Quiet)
        }
    }) {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
            AppFace(a.entry, a.app, 48.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
                val (mark, words) = standing(a)
                Marked(mark, words)
                Note(listOfNotNull(a.entry.version.takeIf { it.isNotBlank() }?.let { tr("Version {}", it) }, a.entry.size.takeIf { it > 0 }?.let { num(Formatter.formatShortFileSize(context, it)) }).joinToString(" · "))
            }
        }
        Note(when {
            a.pkg in Stores.only -> tr("It shares parts with Android, so it always comes from the store.")
            a.entry.own -> tr("It came with the phone. Another phone has its own, or gets it from the store.")
            a.missing -> tr("No store gives it back. Without its file it's gone with this phone.")
            else -> tr("Without root its logins and chats stay behind.")
        })
        if (a.files.isNotEmpty()) {
            QeftoText(if (a.files.size == 1) tr("Its copy") else tr("Its copies"), Modifier.semantics { heading() }, style = Qefto.type.headline)
            Note(tr("Turn one on to keep it for good. Of the others, the last two stay."))
            a.files.forEachIndexed { i, file ->
                if (i > 0) GlassDivider()
                ToggleRow(if (file.version.isBlank()) tr("An earlier version") else tr("Version {}", file.version), "${savedDay(file.at).replaceFirstChar { it.uppercase() }} · ${num(Formatter.formatShortFileSize(context, file.node.size))}", file.kept, { on -> change(file) { PhoneSets.keep(it, file.node, on) } })
            }
        }
        Note(a.pkg)
    }
    if (deleting) GlassDialog({ deleting = false }, tr("Delete {}'s copies?", a.entry.label), actions = {
        ButtonRow {
            GlassButton(tr("Keep them"), { deleting = false }, Modifier.weight(1f))
            GlassButton(tr("Delete for good"), { deleting = false; a.files.forEach { f -> change(f, then = close) { it.delete(f.node.id) } } }, Modifier.weight(1f), kind = ButtonKind.Danger)
        }
    }) { Note(if (a.entry.returns) tr("It can still come back from its store.") else tr("No store gives it back after that.")) }
}

/** How far Qefto gets into other apps: with nothing extra, with Shizuku, with root. Only the first is in this version, and it says so. */
@Composable
internal fun LevelsSheet(close: () -> Unit) = GlassDialog(close, tr("What Qefto can reach")) {
    ThingRow(tr("Nothing extra"), { Well(R.drawable.ic_apps) }, { Marked(Mark.Safe, tr("How it works now")); Note(tr("App files and the list. Installing again takes one tap each.")) })
    GlassDivider()
    ThingRow("Shizuku", { Well(R.drawable.ic_plug) }, { Note(tr("All apps at once, their permissions, Wi-Fi passwords, and your messages.")) })
    GlassDivider()
    ThingRow("Root", { Well(R.drawable.ic_key) }, { Note(tr("Also the apps' own data: logins, chats, game saves. Not banks and authenticators.")) })
    Note(tr("Qefto can't use Shizuku or root yet. Everything here works without them."))
}

// ---- Installing again --------------------------------------------------------------------------------------------------------

/** Tells [AppsBack] when its page goes behind a store's and comes back, and holds it once the page is left. */
@Composable
internal fun BackWatch() {
    val context = LocalContext.current
    LifecycleResumeEffect(Unit) { AppsBack.look(context); AppsBack.back(); onPauseOrDispose { AppsBack.left() } }
    DisposableEffect(Unit) { onDispose { AppsBack.pause() } }
}

/** What's happening with the apps now, in a line for each: who asks, and what to tap. */
internal fun backHint(going: AppsBack.Going): String = when {
    going.permission -> tr("Android asks once whether Qefto may install apps.")
    going.paused -> tr("It stands still. What's done stays done.")
    else -> when (going.one?.at) {
        AppsBack.At.Fetching -> tr("Fetching its file from your cloud")
        AppsBack.At.Asking -> tr("Android asks: tap Install")
        AppsBack.At.Opened -> tr("Tap Install in the store, then come back here")
        AppsBack.At.Waiting -> (going.one?.way as? AppsBack.Way.Store)?.let { tr("{} opens now", Stores.name(it.from).orEmpty()) }.orEmpty()
        else -> ""
    }
}

/** The buttons under it: allow, hold, go on, or pass over the one that's stuck. */
@Composable
internal fun BackButtons(going: AppsBack.Going) {
    val context = LocalContext.current
    val m = Modifier.fillMaxWidth()
    if (going.permission) {
        // Back from Android's page with a yes: it goes on by itself.
        LifecycleResumeEffect(Unit) { if (ApkInstaller.allowed(context)) AppsBack.goOn(); onPauseOrDispose { } }
        GlassButton(tr("Allow"), { runCatching { context.startActivity(ApkInstaller.allowIntent(context)) } }, m, kind = ButtonKind.Primary)
    } else if (going.paused) GlassButton(tr("Go on"), { AppsBack.goOn() }, m, kind = ButtonKind.Primary)
    else ButtonRow {
        GlassButton(tr("Pause"), { AppsBack.pause() }, Modifier.weight(1f), icon = R.drawable.ic_pause)
        if (going.one?.at.let { it == AppsBack.At.Asking || it == AppsBack.At.Opened }) GlassButton(tr("Skip this one"), { AppsBack.skip() }, Modifier.weight(1f))
    }
}

/** From the Apps tab: one app or a few, each with what became of it. */
@Composable
internal fun BackSheet(close: () -> Unit) {
    val going by AppsBack.current.collectAsState()
    val g = going ?: return
    BackWatch()
    GlassDialog(close, if (g.finished) (if (g.here == g.all.size) tr("They're back on the phone") else tr("{} of {} are back", g.here, g.all.size)) else if (g.all.size == 1) tr("Installing {}", g.all[0].entry.label) else tr("Installing {} of {}", g.done + 1, g.all.size),
        actions = { if (g.finished) GlassButton(tr("Done"), close, kind = ButtonKind.Primary) else BackButtons(g) }) {
        if (!g.finished) Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { Note(backHint(g)) }
        g.all.forEachIndexed { i, one ->
            if (i > 0) GlassDivider()
            ThingRow(one.entry.label, { AppFace(one.entry, null) }, { BackLine(one) })
        }
    }
}

@Composable
internal fun BackLine(one: AppsBack.One) = when (one.at) {
    AppsBack.At.Here -> Marked(Mark.Safe, tr("It's here"))
    AppsBack.At.Failed -> Marked(Mark.Not, told(one.why).ifBlank { tr("The install failed.") })
    AppsBack.At.Coming -> Marked(Mark.Not, told(AppsBack.NOT_YET))
    AppsBack.At.Fetching -> GlassProgress(one.part, Modifier.fillMaxWidth().padding(vertical = QeftoSpace.xs))
    else -> Note(when (val way = one.way) { is AppsBack.Way.Store -> tr("From {}", Stores.name(way.from).orEmpty()); is AppsBack.Way.File -> tr("From its saved file"); else -> "" })
}
