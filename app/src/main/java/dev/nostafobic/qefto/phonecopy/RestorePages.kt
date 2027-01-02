package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudPhase
import dev.nostafobic.qefto.cloud.awaitReady
import dev.nostafobic.qefto.cloud.resume
import dev.nostafobic.qefto.design.ButtonKind
import dev.nostafobic.qefto.design.ButtonRow
import dev.nostafobic.qefto.design.ChoiceRow
import dev.nostafobic.qefto.design.EmptyState
import dev.nostafobic.qefto.design.GlassButton
import dev.nostafobic.qefto.design.GlassDialog
import dev.nostafobic.qefto.design.GlassDivider
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.Note
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.SectionCard
import dev.nostafobic.qefto.design.ToggleRow
import dev.nostafobic.qefto.design.WordsAndButton
import dev.nostafobic.qefto.design.num
import dev.nostafobic.qefto.design.rememberReducedMotion
import dev.nostafobic.qefto.design.told
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.files.PhoneFiles
import dev.nostafobic.qefto.ui.shell.Destination
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.PageIntro
import dev.nostafobic.qefto.ui.shell.QeftoPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/*
 * Switch on a new phone (3.0.0, docs/v3/06-restore.md): the offer, the phone filling up, what's left for the person, and the
 * Restore tab. What's done and how is in Restore.kt.
 */

/** Bytes in a few letters: "1.2 GB". */
private fun size(context: Context, bytes: Long) = num(Formatter.formatShortFileSize(context, bytes))

// ---- The offer -------------------------------------------------------------------------------------------------------------------

/** "Bring back your Galaxy A54?": what its copy has, and the three ways on. [later]: "Not now", on a phone that never answered. */
@Composable
internal fun OfferPage(phone: OldPhone, setUp: Boolean, go: (Destination) -> Unit, clean: (drop: Boolean) -> Unit, begun: () -> Unit, back: (() -> Unit)? = null, later: (() -> Unit)? = null, /** It comes from an emergency file: what its check said. */ file: Plan? = null) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val can = remember(phone) { Restore.can(phone) }
    var left by rememberSaveable(phone.id) { mutableStateOf(emptyList<String>()) }
    var skip by rememberSaveable(phone.id) { mutableStateOf(emptyList<String>()) }
    var sheet by rememberSaveable { mutableStateOf("") }
    var same by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val pick = can.filterTo(LinkedHashSet()) { it.key !in left }
    val gone = phone.missing
    val names = gone.joinToString(", ")
    fun begin() { scope.launch { Restore.begin(context, phone, same, pick, skip.toSet(), file = file?.ticket.orEmpty()); Restore.start(context); begun() } }
    // Every no is fine: the kind it was for is named at the end, and can be brought later.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { begin() }
    val start: (Boolean?) -> Unit = { which -> same = which; sheet = ""; val need = Restore.needs(context, pick); if (need.isEmpty()) begin() else ask.launch(need.toTypedArray()) }
    /** On a phone that has a copy of its own there's nothing to ask: it only takes what the other one had. */
    val on: () -> Unit = { if (setUp || file != null) start(null) else sheet = "same" }
    val folders = phone.folders.filter { it.path !in skip }.sumOf { it.bytes }.takeIf { Piece.Folders in pick } ?: 0L
    val down = folders + if (Piece.Photos in pick) phone.photoBytes else 0L
    val free = remember(sheet) { runCatching { PhoneFiles.root.usableSpace }.getOrDefault(Long.MAX_VALUE) }
    QeftoPage {
        LargeTitle(tr("Bring back your {}?", phone.label), onBack = back, summary = file?.let { tr("From its emergency file, {}", dev.nostafobic.qefto.design.dayText(it.at)) })
        GlassPanel {
            Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
                if (file != null && !phone.newer) {
                    val (mark, words) = EmergencyCheck.says(file)
                    Marked(mark, words, style = Qefto.type.headline)
                    listOf(EmergencyCheck.lost(file), if (file.answer.newer > 0) tr("You made a newer one on {}.", dev.nostafobic.qefto.design.dayText(file.answer.newer)) else "").filter { it.isNotEmpty() }.forEach { Note(it) }
                    if (file.missed > 0) Note(if (file.missed == 1) tr("1 file couldn't be read when it was made.") else tr("{} files couldn't be read when it was made.", count(file.missed)))
                    Note(tr("Nothing on this phone is overwritten."))
                } else {
                QeftoText(if (phone.newer) tr("This copy needs a newer Qefto") else if (gone.isNotEmpty()) tr("Part of it is in another account") else tr("Last copy {}", whenText(phone.last)), Modifier.semantics { heading() }, style = Qefto.type.title)
                Note(if (phone.newer) tr("Update Qefto here first, then come back.") else if (gone.isNotEmpty()) tr("This phone isn't signed in to {}.", names) else tr("Nothing on this phone is overwritten."))
                }
            }
            PhoneAround(Piece.entries.associateWith { p -> val c = phone.pieces[p]; when {
                c == null -> PieceSays(0f, Mark.Out, tr("Not in it")); c.here -> PieceSays(1f, Mark.Safe, count(c.count)); else -> PieceSays(0f, Mark.Not, tr("In {}", c.where)) } }, pose = PhonePose.Home, ghost = true)
            if (!phone.newer) {
                if (gone.isNotEmpty()) GlassButton(tr("Sign in to {}", gone[0]), { go(Destination.CloudSettings) }, Modifier.fillMaxWidth(), icon = R.drawable.ic_telegram, kind = ButtonKind.Primary)
                else GlassButton(tr("Bring it back"), on, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, enabled = pick.isNotEmpty())
                if (file == null) ButtonRow {
                    if (gone.isNotEmpty()) GlassButton(tr("Go on without it"), { sheet = "without" }, Modifier.weight(1f), enabled = pick.isNotEmpty())
                    if (!setUp) GlassButton(tr("Start a new copy"), { sheet = "new" }, Modifier.weight(1f))
                    if (later != null && gone.isEmpty()) GlassButton(tr("Not now"), later, Modifier.weight(1f))
                }
            }
        }
        if (!phone.newer) GlassPanel {
            val outs = can.filter { it !in pick }.map { it.title } + phone.folders.filter { it.path in skip }.map { it.name.ifEmpty { tr("Files in no folder") } }
            ThingRow(tr("What comes back"), { Well(R.drawable.ic_list) }, {
                Note(if (outs.isEmpty()) tr("Everything") else tr("Left out: {}", outs.joinToString(", ")))
                if (down > free) Marked(Mark.Not, tr("Needs {}, {} free", size(context, down), size(context, free)))
            }, { sheet = "choose" })
            phone.pieces[Piece.Messages]?.takeIf { it.count > 0 }?.let { m ->
                GlassDivider()
                ThingRow(if (m.count == 1) tr("1 message waits") else tr("{} messages wait", count(m.count)), { Well(R.drawable.ic_chat) }, { Note(tr("Android lets no other app write them. They stay in the copy.")) })
            }
        }
        if (later != null && gone.isNotEmpty()) GlassButton(tr("Not now"), later, Modifier.fillMaxWidth(), kind = ButtonKind.Quiet)
    }
    when (sheet) {
        "same" -> SameSheet(phone, start) { sheet = "" }
        "choose" -> ChooseSheet(phone, can, pick, skip, down, free, { p, want -> left = if (want) left - p.key else left + p.key }, { path, want -> skip = if (want) skip - path else skip + path }) { sheet = "" }
        "without" -> GlassDialog({ sheet = "" }, tr("Without {} these won't come back", names), actions = {
            GlassButton(tr("Sign in to {}", gone.firstOrNull().orEmpty()), { sheet = ""; go(Destination.CloudSettings) }, icon = R.drawable.ic_telegram, kind = ButtonKind.Primary)
            GlassButton(tr("Go on without it"), { sheet = ""; on() }, kind = ButtonKind.Quiet)
        }) {
            Piece.entries.filter { phone.pieces[it]?.where?.isNotEmpty() == true }.forEachIndexed { i, p -> if (i > 0) GlassDivider(); ThingRow(p.title, { Well(p.icon) }) }
            Note(tr("They stay in that account. You can sign in later and bring them then."))
        }
        "new" -> CleanSheet(tr("A new copy for this {}", remember { SwitchBook.phoneLabel() }), phone, { drop -> sheet = ""; clean(drop); if (drop) toast.show(tr("The old copy goes once the new one is complete.")) }) { sheet = "" }
    }
}

/** After a reset it's the same phone with nothing on it: only the person knows. The likelier answer comes first. */
@Composable
internal fun SameSheet(phone: OldPhone, answer: (Boolean) -> Unit, close: () -> Unit) {
    val likely = phone.model.ifEmpty { phone.label } == remember { SwitchBook.phoneLabel() }
    val yes: @Composable () -> Unit = { GlassButton(tr("Yes, it was reset"), { answer(true) }, kind = if (likely) ButtonKind.Primary else ButtonKind.Secondary) }
    val no: @Composable () -> Unit = { GlassButton(tr("No, it's another phone"), { answer(false) }, kind = if (likely) ButtonKind.Secondary else ButtonKind.Primary) }
    GlassDialog(close, tr("Is this the same phone as before?"), actions = { if (likely) { yes(); no() } else { no(); yes() } }) {
        QeftoText(tr("After a reset or a new system it's the same phone with nothing on it. Nothing is copied from it until you answer."), style = Qefto.type.body)
        Note(tr("The same phone goes on with its old copy. Another one starts its own, and the old copy stays as it is."))
    }
}

@Composable
private fun ChooseSheet(phone: OldPhone, can: Set<Piece>, pick: Set<Piece>, skip: List<String>, down: Long, free: Long, set: (Piece, Boolean) -> Unit, folder: (String, Boolean) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val metered = remember { !PhoneFacts.unmetered(context) }
    GlassDialog(close, tr("What comes back"), actions = { GlassButton(tr("Done"), close, kind = ButtonKind.Primary) }) {
        val kinds = can.filter { (it != Piece.Photos || phone.file) && it != Piece.Folders }
        kinds.forEachIndexed { i, p ->
            if (i > 0) GlassDivider()
            val n = count(phone.pieces.getValue(p).count)
            ToggleRow(p.title, if (p == Piece.Apps) tr("{} · one tap each", n) else if (p == Piece.Photos) "$n · ${size(context, phone.photoBytes)}" else n, p in pick, { set(p, it) }, icon = p.icon)
        }
        if (Piece.Folders in can) phone.folders.filter { it.files > 0 }.forEach { f ->
            GlassDivider()
            ToggleRow(f.name.ifEmpty { tr("Files in no folder") }, "${if (f.files == 1) tr("1 file") else tr("{} files", count(f.files))} · ${size(context, f.bytes)}", Piece.Folders in pick && f.path !in skip, { want -> if (want && Piece.Folders !in pick) set(Piece.Folders, true); folder(f.path, want) }, icon = R.drawable.ic_folder)
        }
        if (down > free) Marked(Mark.Not, tr("Needs {}, {} free", size(context, down), size(context, free)))
        else if (down > 0 && metered && !phone.file) Marked(Mark.Not, tr("You're on mobile data. {} would come down.", size(context, down)))
        if (Piece.Photos in can && !phone.file) Note(tr("Photos stay in the cloud. They show at once and come down when you open one."))
    }
}

/** Another copy of a phone: beside the old one, or in its place. Nothing goes before the new one is complete, and deleting is asked about once more. */
@Composable
internal fun CleanSheet(title: String, old: OldPhone, start: (drop: Boolean) -> Unit, close: () -> Unit) {
    var drop by rememberSaveable { mutableStateOf(false) }
    var sure by rememberSaveable { mutableStateOf(false) }
    if (sure) { DropSheet(old, tr("It goes once the new copy is complete, so there's always one. After that nobody can bring it back."), tr("Keep it"), tr("Delete it then"), { start(true) }) { sure = false; drop = false }; return }
    GlassDialog(close, title, actions = { GlassButton(tr("Start"), { if (drop) sure = true else start(false) }, kind = ButtonKind.Primary) }) { CleanChoice(old.label, drop) { drop = it } }
}

@Composable
internal fun CleanChoice(name: String, drop: Boolean, set: (Boolean) -> Unit) = Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
    ChoiceRow(R.drawable.ic_duplicate, tr("Keep the old one too"), tr("{} stays in your cloud. You can bring it back at any time.", name), !drop, { set(false) })
    ChoiceRow(R.drawable.ic_trash, tr("Delete the old one and start clean"), tr("Its contacts, calls, messages and apps. Photos and folders in Cloud stay."), drop, { set(true) })
}

@Composable
private fun DropSheet(old: OldPhone, words: String, no: String, yes: String, drop: () -> Unit, close: () -> Unit) = GlassDialog(close, tr("Delete {}?", old.label), actions = {
    ButtonRow { GlassButton(no, close, Modifier.weight(1f)); GlassButton(yes, drop, Modifier.weight(1f), kind = ButtonKind.Danger) }
}) {
    CopyKind.entries.mapNotNull { k -> old.pieces[k.piece]?.takeIf { it.count > 0 }?.let { k to it.count } }.forEach { (k, n) -> Counted(k.title, k.icon, n) }
    Note(words)
}

@Composable
private fun Counted(name: String, icon: Int, n: Int) = ThingRow(name, { Well(icon) }) { QeftoText(count(n), Modifier.padding(end = QeftoSpace.xs), style = Qefto.type.label, color = QeftoColors.Muted) }

// ---- The phone filling up --------------------------------------------------------------------------------------------------------

/** How much of [piece] is here: all of it once it's done without a loss, and never quite all while something is missing. */
internal fun filled(piece: Piece, s: RestoreState, going: Restore.Going?): Float {
    val t = s.done[piece]
    if (t != null) return if (t.failed == 0) 1f else if (t.of == 0) 0f else ((t.of - t.failed) / t.of.toFloat()).coerceIn(0f, 0.97f)
    return if (going?.piece == piece && going.of > 0) (going.done / going.of.toFloat()).coerceIn(0f, 0.97f) else 0f
}

/** How far the case has closed: what waits, is in another account or was left out keeps it open. */
internal fun closed(s: RestoreState): Float = (s.counts.keys + s.where.keys).let { all -> if (all.isEmpty()) 0f else all.count { p -> s.done[p]?.failed == 0 } / all.size.toFloat() }

/** A phone on its way back, or, once it's over, what's left. It takes Home's place until the person is done with it. */
@Composable
internal fun BringingPage(s: RestoreState, go: (Destination) -> Unit, done: () -> Unit) {
    DisposableEffect(Unit) { RestoreWork.shown = true; onDispose { RestoreWork.shown = false } }
    if (!s.going) { BackPage(s, go, done); return }
    val context = LocalContext.current
    val going by Restore.current.collectAsState()
    val asking by AppsBack.current.collectAsState()
    val all by Restore.apps.collectAsState()
    val faces by Restore.faces.collectAsState()
    val reduced = rememberReducedMotion()
    val g = going
    val apps = asking.takeIf { g?.piece == Piece.Apps }
    val still = g == null || g.paused || apps?.paused == true
    val pictures by produceState(emptyList<ImageBitmap>(), all) { value = withContext(Dispatchers.Default) { all.mapNotNull { it.icon }.take(14).mapNotNull { b -> runCatching { BitmapFactory.decodeByteArray(b, 0, b.size).asImageBitmap() }.getOrNull() } } }
    val parts = Piece.entries.associateWith { p -> animateFloatAsState(filled(p, s, g), if (reduced) snap() else tween(300), label = p.key) }
    val rim = animateFloatAsState(closed(s), if (reduced) snap() else tween(700), label = "Case")
    if (g?.piece == Piece.Apps) BackWatch()
    QeftoPage {
        LargeTitle(tr("Bringing it back"), summary = if (s.same) tr("The same phone: it goes on with its old copy.") else tr("The copy of the {} stays as it is.", s.label))
        GlassPanel {
            Flight(s.counts.keys, { parts.getValue(it).value }, g?.piece, moving = !still && g?.piece != null && (g.piece != Piece.Apps || apps?.one?.at != AppsBack.At.Opened), rim = { rim.value }, oldName = tr("Copy of {}", s.label), newName = remember { SwitchBook.phoneLabel() },
                out = s.counts.keys - s.pick, faces = faces, apps = pictures)
            val next = g?.piece ?: Restore.next(s)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
                QeftoText(listOfNotNull(next?.title, g?.takeIf { it.of > 0 && (it.piece != Piece.Photos || s.file.isNotEmpty()) }?.let { tr("{} of {}", count(it.done), count(it.of)) }).joinToString(" · "), Modifier.semantics { heading() }, style = Qefto.type.title, textAlign = TextAlign.Center)
                // Two lines kept free, so nothing jumps where one language needs the second.
                QeftoText(hint(context, g, apps, next, s.file.isNotEmpty(), remember(s.file) { EmergencyOpen.drive(s.file) }), Modifier.heightIn(min = 40.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = Qefto.type.callout, color = QeftoColors.Muted, textAlign = TextAlign.Center)
            }
            when {
                g?.why == Restore.FILES -> {
                    LifecycleResumeEffect(Unit) { if (PhoneFiles.granted) Restore.goOn(context); onPauseOrDispose { } }
                    GlassButton(tr("Allow"), { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary)
                }
                apps != null && !apps.finished -> { BackButtons(apps); GlassButton(tr("The rest later"), { Restore.leaveApps() }, Modifier.fillMaxWidth(), kind = ButtonKind.Quiet) }
                still -> GlassButton(tr("Go on where it was"), { Restore.goOn(context) }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary)
                else -> GlassButton(tr("Pause"), { Restore.pause() }, Modifier.fillMaxWidth(), icon = R.drawable.ic_pause)
            }
            GlassDivider()
            Six(s, g?.piece)
        }
        if (still && apps == null) GlassButton(tr("End it here"), { Restore.end(context) }, Modifier.fillMaxWidth(), kind = ButtonKind.Quiet)
    }
}

private fun hint(context: Context, g: Restore.Going?, apps: AppsBack.Going?, next: Piece?, file: Boolean, drive: Boolean): String = when {
    file && (next == Piece.Folders || next == Piece.Photos) && (g == null || g.of == 0 && !g.paused) -> if (drive) tr("They go on by themselves. Leave the drive plugged in.") else tr("They go on by themselves.")
    next == Piece.Folders && (g == null || g.of == 0 && !g.paused) -> tr("They go on by themselves, as soon as there's internet.")
    g == null -> tr("It stopped. Nothing is lost, and nothing comes twice.")
    apps != null -> listOfNotNull(apps.one?.takeIf { !it.over && !apps.permission }?.entry?.label, backHint(apps).takeIf { it.isNotEmpty() }).joinToString(": ")
    g.why.isNotEmpty() -> told(g.why)
    g.paused -> tr("It stands still. What's done stays done.")
    drive && g.bytes > 0 -> tr("{} to go. Leave the drive plugged in.", size(context, g.bytes))
    g.piece == Piece.Photos && !file -> tr("They stay in the cloud, and show at once")
    g.bytes > 0 -> tr("{} to go. You can use the phone meanwhile.", size(context, g.bytes))
    else -> tr("By itself")
}

/** The six kinds and how far each is. */
@Composable
private fun Six(s: RestoreState, now: Piece?) = Column(verticalArrangement = Arrangement.spacedBy(QeftoSpace.s)) {
    Restore.order(s).chunked(3).forEach { row -> Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(QeftoSpace.s)) { row.forEach { p ->
        val t = s.done[p]
        val mark = when { t != null -> if (t.failed == 0) Mark.Safe else Mark.Not; p in s.pick || p in s.where -> Mark.Not; else -> Mark.Out }
        Row(Modifier.weight(1f).graphicsLayer { alpha = if (t != null || p == now) 1f else 0.66f }.clearAndSetSemantics { contentDescription = "${p.title}: ${mark.title}" }, Arrangement.spacedBy(QeftoSpace.xs + 2.dp), Alignment.CenterVertically) {
            MarkDot(mark); QeftoText(p.title, style = Qefto.type.callout, color = QeftoColors.Muted, maxLines = 1)
        }
    } } }
}

// ---- What's left for the person ----------------------------------------------------------------------------------------------------

/** An app that isn't here, and why. */
internal class NotHere(val entry: AppEntry, val why: String, val file: AppFile?)

/** "Your phone is back": what came, what didn't and why, and what only the person can do. */
@Composable
internal fun BackPage(s: RestoreState, go: (Destination) -> Unit, done: () -> Unit, made: List<NotHere>? = null) {
    // [found]: null while the list can't be read, offline for one; then what was counted before stands, and nothing is called here that wasn't.
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val asking by AppsBack.current.collectAsState()
    var round by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { round++; onPauseOrDispose { } }
    // Looked at anew each time: a store brings some minutes later.
    val found by produceState(made, s, round, asking == null) { if (made == null && Piece.Apps in s.pick) value = notHere(context, s) ?: value }
    val missing = found.orEmpty()
    val lost = found?.size ?: s.done[Piece.Apps]?.failed ?: 0
    val accounts = dev.nostafobic.qefto.rememberAccounts()
    val away by produceState(s.where.values.distinct(), s, accounts) { if (s.where.isNotEmpty() && made == null) value = OldPhones.one(OldPhones.places(context), s.id).missing.let { gone -> s.where.values.distinct().filter { it in gone } } }
    var sheet by rememberSaveable { mutableStateOf("") }
    fun again(piece: Piece) { RestoreBook.update(context) { it.copy(finished = 0L, done = it.done - piece, pick = it.pick + piece, apps = if (piece == Piece.Apps) emptyMap() else it.apps) }; Restore.start(context) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { s.done.filterValues { t -> t.why == Restore.NO }.keys.forEach { again(it) } }
    val apps = s.done[Piece.Apps]
    val says = Piece.entries.associateWith { p -> val t = s.done[p]; when {
        p == Piece.Apps && t != null -> if (lost == 0) PieceSays(1f, Mark.Safe, count(t.of)) else PieceSays(((t.of - lost) / t.of.coerceAtLeast(1).toFloat()).coerceIn(0f, 0.97f), Mark.Not, tr("{} of {}", count((t.of - lost).coerceAtLeast(0)), count(t.of)))
        t != null && t.failed == 0 -> PieceSays(1f, Mark.Safe, if (p == Piece.Folders) tr("All {}", s.counts[p] ?: 0) else count(s.counts[p] ?: t.of))
        t != null -> PieceSays(filled(p, s, null), Mark.Not, if (t.failed == t.of) tr("Didn't come") else tr("{} missing", count(t.failed)))
        p in s.where -> PieceSays(0f, Mark.Not, tr("In {}", s.where.getValue(p)))
        p in s.pick || p == Piece.Messages && p in s.counts -> PieceSays(0f, Mark.Not, tr("Waiting"))
        p in s.counts -> PieceSays(0f, Mark.Out, tr("Left out"))
        else -> PieceSays(0f, Mark.Out, tr("Not in it"))
    } }
    val whole = says.filterKeys { it in s.counts || it in s.where }.values.all { it.mark == Mark.Safe }
    QeftoPage {
        LargeTitle(tr("Your phone is back"), summary = remember { SwitchBook.phoneLabel() })
        GlassPanel {
            Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
                QeftoText(if (away.isNotEmpty()) tr("What this account has is here") else if (whole) tr("All of it is here") else tr("Everything that can come back is here"), Modifier.semantics { heading() }, style = Qefto.type.title)
                Note(tr("Nothing was overwritten, and nobody is there twice."))
            }
            val reduced = rememberReducedMotion()
            val rim = animateFloatAsState(closed(s).let { if (lost > 0) minOf(it, 0.9f) else it }, if (reduced) snap() else tween(900), label = "Case")
            PhoneAround(says, rim = { rim.value }, open = { p -> sheet = if (p == Piece.Apps && missing.isNotEmpty()) "apps" else p.key })
        }
        val google = s.done[Piece.Contacts]?.left ?: 0
        val no = s.done.filterValues { it.failed > 0 }.filterKeys { it != Piece.Apps || s.done.getValue(it).why.isNotEmpty() }
        val stays by produceState(0, round) { value = CheckRun.staying(context).size }
        SectionCard(tr("Left for you")) {
            var n = 0
            @Composable fun line(title: String, icon: @Composable () -> Unit, under: @Composable () -> Unit, button: String = "", act: (() -> Unit)? = null, open: (() -> Unit)? = null) {
                if (n++ > 0) GlassDivider()
                if (act == null) ThingRow(title, icon, under, open)
                else WordsAndButton(androidx.compose.ui.unit.TextUnit(150f, androidx.compose.ui.unit.TextUnitType.Sp), QeftoSpace.s, { ThingRow(title, icon, under) }) { GlassButton(button, act, Modifier.semantics { contentDescription = "$button: $title" }, kind = ButtonKind.Chip) }
            }
            away.forEach { name -> line(tr("Sign in to {}", name), { Well(R.drawable.ic_telegram) }, { Marked(Mark.Not, tr("The rest is in that account")) }, tr("Sign in"), { go(Destination.CloudSettings) }) }
            if (s.where.isNotEmpty() && away.isEmpty()) line(tr("The other account is in now"), { Well(R.drawable.ic_telegram) }, { Note(tr("Bring the rest from it.")) }, tr("Bring it"), { scope.launch { rest(context, s) } })
            no.forEach { (p, t) -> line(p.title, { Well(p.icon) }, { Marked(Mark.Not, told(t.why).ifEmpty { if (t.failed == 1) tr("1 file didn't come") else tr("{} files didn't come", count(t.failed)) }) }, tr("Try again"), { val need = Restore.needs(context, setOf(p)); if (t.why == Restore.NO && need.isNotEmpty()) ask.launch(need.toTypedArray()) else again(p) }) }
            (s.pick - s.done.keys).forEach { p -> line(p.title, { Well(p.icon) }, { Marked(Mark.Not, tr("Not brought yet")) }, tr("Bring it"), { again(p) }) }
            if (missing.isNotEmpty()) line(if (missing.size == 1) tr("1 app didn't come back") else tr("{} apps didn't come back", missing.size), { Pile(missing.map { it.entry }) }, { Note(tr("See why, one by one")) }, open = { sheet = "apps" })
            if (google > 0) line(tr("{} contacts come with your Google account", count(google)), { Well(R.drawable.ic_google) }, { Note(tr("Still not there after a while? Bring them from the copy.")) }, tr("Bring them"), { scope.launch {
                val back = runCatching { Restore.google(context, s.id) }.getOrNull()
                toast.show(if (back == null) tr("Couldn't bring them back: {}", told(Restore.AWAY)) else if (back == 0) tr("They're all here already") else tr("{} contacts are back", count(back)), error = back == null)
            } })
            if (s.counts[Piece.Messages].let { it != null && it > 0 }) line(tr("{} messages wait", count(s.counts.getValue(Piece.Messages))), { Well(R.drawable.ic_chat) }, { Note(tr("Android lets no other app write them. They stay in the copy.")) })
            if (apps != null && stays > 0) line(if (stays == 1) tr("Sign in again in 1 app") else tr("Sign in again in {} apps", stays), { Well(R.drawable.ic_key) }, { Note(tr("Android keeps their logins to itself.")) }, open = { sheet = "sign" })
            if (remember(round) { CameraBackup.settings(context).folders.isEmpty() } && s.counts.containsKey(Piece.Folders) && (s.file.isEmpty() || EmergencyOpen.now?.reader?.list?.card?.folders?.isNotEmpty() == true)) line(tr("Back up the same folders here"), { Well(R.drawable.ic_backup) }, { Note(tr("Folder backup is off on this phone.")) }, tr("Turn on"), { scope.launch {
                val some = Restore.sameFolders(context, s.id)
                toast.show(if (some.isEmpty()) tr("None of them is on this phone. Choose others in Folder backup.") else tr("{} will be backed up", some.joinToString(", "))); round++
            } })
            line(tr("Keyboard and launcher"), { Well(R.drawable.ic_settings) }, { Note(tr("Qefto can't choose these for you.")) }, tr("Open"), { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } })
        }
        GlassButton(tr("Done"), done, Modifier.fillMaxWidth(), kind = ButtonKind.Primary)
    }
    when (sheet) {
        "" -> Unit
        "apps" -> NotHereSheet(missing, { one, way -> AppsBack.start(context, listOf(AppsBack.One(one.entry, way))) }) { sheet = "" }
        "sign" -> StayingSheet { sheet = "" }
        else -> Piece.entries.firstOrNull { it.key == sheet }?.let { p -> TallySheet(p, s, says.getValue(p)) { sheet = "" } }
    }
    if (asking != null) BackSheet { AppsBack.stop(); round++ }
}

/** What came of one kind, in numbers. */
@Composable
private fun TallySheet(piece: Piece, s: RestoreState, says: PieceSays, close: () -> Unit) = GlassDialog(close, piece.title) {
    val t = s.done[piece]
    Marked(says.mark, says.words)
    if (t != null && (piece != Piece.Photos || s.file.isNotEmpty())) {
        val rows = listOf(tr("Came back") to t.back, tr("Were here already") to t.there, tr("Come with your Google account") to t.left, tr("Didn't come") to t.failed).filter { it.second > 0 }
        rows.forEachIndexed { i, (name, n) -> if (i > 0) GlassDivider(); Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(QeftoSpace.m), Alignment.CenterVertically) { QeftoText(name, Modifier.weight(1f), style = Qefto.type.body); QeftoText(count(n), style = Qefto.type.label) } }
        if (t.left > 0) Note(tr("Google brings its own back by itself. The others came from your copy, so nobody is there twice."))
        if (piece == Piece.Folders && t.there > 0) Note(tr("What was here stayed as it is, also where the copy had another version."))
    }
    if (piece == Piece.Photos && s.file.isEmpty()) Note(tr("Photos stay in the cloud. They show at once and come down when you open one."))
    if (t == null && piece in s.where) Note(tr("They stay in that account. You can sign in later and bring them then."))
}

@Composable
private fun Pile(apps: List<AppEntry>) = Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) { apps.take(2).forEach { AppFace(it, null, 28.dp) } }

/** The apps that aren't here, each with its reason and the way that's left. */
@Composable
internal fun NotHereSheet(missing: List<NotHere>, bring: (NotHere, AppsBack.Way) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    GlassDialog(close, if (missing.size == 1) tr("1 app didn't come back") else tr("{} apps didn't come back", missing.size)) {
        missing.forEachIndexed { i, one ->
            if (i > 0) GlassDivider()
            val way = remember(one) { AppsBack.way(context, one.entry, listOfNotNull(one.file)) }
            // The store had its turn; its own file is the other way.
            val other = one.file?.let { AppsBack.Way.File(it) }?.takeIf { way is AppsBack.Way.Store }
            WordsAndButton(androidx.compose.ui.unit.TextUnit(150f, androidx.compose.ui.unit.TextUnitType.Sp), QeftoSpace.s, { ThingRow(one.entry.label, { AppFace(one.entry, null) }, { Note(told(one.why)) }) }) {
                if (way != AppsBack.Way.None) Row(horizontalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
                    GlassButton(if (way is AppsBack.Way.Store) Stores.name(way.from).orEmpty() else tr("Try again"), { bring(one, way) }, Modifier.semantics { contentDescription = tr("Install {}", one.entry.label) }, kind = ButtonKind.Chip)
                    if (other != null) GlassButton(tr("File"), { bring(one, other) }, Modifier.semantics { contentDescription = "${one.entry.label}: ${tr("From its saved file")}" }, kind = ButtonKind.Chip)
                }
            }
        }
    }
}

/** The apps that are wanted and aren't on the phone now; null where the old phone's list can't be read. */
internal suspend fun notHere(context: Context, s: RestoreState): List<NotHere>? = runCatching {
    val files = (if (s.file.isEmpty()) OldPhones.places(context) else Restore.from(context, s)).flatMap { PhoneSets.apps(it.index, s.id) }.groupBy { it.pkg }
    Restore.wanted(context, Restore.list(context, s.id)).filterNot { AppsBack.door.installed(context, it.pkg) }.map { NotHere(it, s.apps[it.pkg].orEmpty().ifEmpty { AppsBack.NOT_YET }, files[it.pkg]?.firstOrNull()) }
}.getOrNull()

/** What was in the other account, now that it's signed in: added to the same way back. */
private suspend fun rest(context: Context, s: RestoreState) {
    val phone = OldPhones.one(Restore.places(context), s.id)
    val more = Restore.can(phone).filter { it in s.where }.toSet()
    RestoreBook.update(context) { it.copy(finished = 0L, pick = it.pick + more, done = it.done - more, where = phone.pieces.mapValues { p -> p.value.where }.filterValues { w -> w.isNotEmpty() }, counts = it.counts + phone.pieces.mapValues { p -> p.value.count }.filterValues { n -> n > 0 }) }
    Restore.start(context)
}

// ---- The Restore tab -----------------------------------------------------------------------------------------------------------------

@Composable
internal fun RestoreTab(phones: List<OldPhone>?, known: Known?, book: SwitchState, back: RestoreState, go: (Destination) -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    QeftoPage {
        LargeTitle(tr("Restore"), intro = PageIntro("switch.restore", tr("Bring back one thing here, or a whole phone on a new one.")))
        if (back.id.isNotEmpty()) GlassPanel { ThingRow(if (back.going) tr("Bringing back your {}", back.label) else tr("Your phone is back"), { Well(R.drawable.ic_phone) }, { Note(if (back.going) tr("It goes on where it was.") else tr("See what's left for you.")) }, { go(Destination.Switch) }) }
        if (book.setUp) SectionCard(tr("On this phone")) {
            val copies = { kind: CopyKind -> OldPhones.places(context).sumOf { PhoneSets.copies(it.index, book.id, kind).size } }
            val people = remember(known) { copies(CopyKind.Contacts) }
            ThingRow(tr("Contacts from an older copy"), { Well(R.drawable.ic_people) }, { Note(if (people == 0) tr("None yet") else if (people == 1) tr("1 copy") else tr("{} copies", people)) }, { open(Inner.COPIES + CopyKind.Contacts.key) }, quiet = people == 0)
            GlassDivider()
            // (Until the phone has been looked at, nobody knows: then it isn't said that there are none.)
            val files = known?.apps?.count { it.files.isNotEmpty() }
            ThingRow(tr("One app"), { Well(R.drawable.ic_apps) }, { Note(when (files) { null -> "…"; 0 -> tr("None yet"); else -> tr("{} saved", count(files)) }) }, { go(Destination.SwitchApps) }, quiet = files == 0)
            GlassDivider()
            val calls = book.kinds[CopyKind.Calls]?.count ?: 0
            ThingRow(tr("Deleted calls"), { Well(R.drawable.ic_call) }, { Note(if (calls == 0) tr("None yet") else tr("{} kept", count(calls))) }, { open(Inner.COPIES + CopyKind.Calls.key) }, quiet = calls == 0)
        }
        // One at a time: what's coming back reads from its own.
        if (!back.going) GlassPanel { ThingRow(tr("Open an emergency file"), { Well(R.drawable.ic_usb) }, { Note(tr("From a USB drive, an SD card or this phone. It works without the internet.")) }, { open(Inner.OPEN) }) }
        if (phones == null) GlassPanel { repeat(2) { dev.nostafobic.qefto.design.SkeletonRow(it) } }
        else if (phones.isEmpty()) EmptyState(R.drawable.ic_phone, tr("No phone in your cloud yet"), tr("A phone is here once Switch has copied it. On a new phone, sign in to the same Telegram account."))
        else SectionCard(tr("Phones in your cloud")) { phones.forEachIndexed { i, p ->
            if (i > 0) GlassDivider()
            ThingRow(p.label, { Well(R.drawable.ic_phone) }, { Note(p.kind); PhoneLine(p, p.id == book.id) }, { sheet = p.id })
        } }
    }
    sheet?.let { id -> phones?.firstOrNull { it.id == id }?.let { p ->
        PhoneSheet(p, mine = p.id == book.id, bring = { sheet = null; open(Inner.OFFER + p.id) }, clean = { drop ->
            sheet = null; SwitchBook.startClean(context, drop); copyNow(context, toast); go(Destination.Switch)
        }, drop = {
            sheet = null
            scope.launch {
                val left = CloudAccounts.all(context).map { Cloud.of(context, it) }.filter { c -> OldPhones.places(context).firstOrNull { it.account == c.accountId }?.let { PhoneSets.of(it.index, p.id) } != null }
                    .filter { c -> runCatching { if (c.engine == null) { c.resume(); c.awaitReady(60_000) }; PhoneSets.drop(c.engine ?: error(""), p.id); c.changed() }.isFailure }
                OldPhones.refresh(context)
                if (left.isEmpty()) toast.show(tr("The copy of {} is deleted", p.label)) else toast.show(tr("Couldn't delete all of them. Check the internet and try again."), error = true)
            }
        }) { sheet = null }
    } }
}

@Composable
private fun PhoneLine(p: OldPhone, mine: Boolean) {
    val old = System.currentTimeMillis() - p.last > java.util.concurrent.TimeUnit.DAYS.toMillis(Standing.OLD_DAYS)
    when {
        p.last <= 0 && p.missing.isNotEmpty() -> Marked(Mark.Not, tr("Part of it is in {}", p.missing.joinToString(", ")))
        p.last <= 0 -> Marked(Mark.Not, if (mine) tr("This phone · not copied yet") else tr("Nothing in it yet"))
        old -> Marked(Mark.Not, Standing.age(System.currentTimeMillis() - p.last))
        else -> Marked(Mark.Safe, if (mine) tr("This phone · {}", whenText(p.last)) else whenText(p.last).replaceFirstChar { it.uppercase() })
    }
}

/** One phone in the cloud: this one can begin anew; another one can come back here, or go. */
@Composable
internal fun PhoneSheet(p: OldPhone, mine: Boolean, bring: () -> Unit, clean: (Boolean) -> Unit, drop: () -> Unit, close: () -> Unit) {
    var fresh by rememberSaveable { mutableStateOf(false) }
    var sure by rememberSaveable { mutableStateOf("") }
    if (sure == "drop") { DropSheet(p, tr("Nobody can bring this phone back after that. Photos and folders in Cloud stay."), tr("Keep it"), tr("Delete for good"), drop) { sure = "" }; return }
    if (sure == "clean") { DropSheet(p, tr("It goes once the new copy is complete, so there's always one. After that nobody can bring it back."), tr("Keep it"), tr("Delete it then"), { clean(true) }) { sure = ""; fresh = false }; return }
    GlassDialog(close, p.label, actions = {
        if (mine) GlassButton(tr("Start"), { if (fresh) sure = "clean" else clean(false) }, kind = ButtonKind.Primary)
        else {
            GlassButton(tr("Bring it back here"), bring, kind = ButtonKind.Primary)
            GlassButton(tr("Delete this copy"), { sure = "drop" }, kind = ButtonKind.Danger)
        }
    }) {
        PhoneLine(p, mine)
        if (mine) { QeftoText(tr("Start a new copy of this phone"), Modifier.semantics { heading() }, style = Qefto.type.headline); CleanChoice(p.label, fresh) { fresh = it } }
        else {
            CopyKind.entries.mapNotNull { k -> p.pieces[k.piece]?.takeIf { it.count > 0 }?.let { k to it.count } }.forEachIndexed { i, (k, n) -> if (i > 0) GlassDivider(); Counted(k.title, k.icon, n) }
            if (p.missing.isNotEmpty() && p.last > 0) Marked(Mark.Not, tr("Part of it is in {}", p.missing.joinToString(", ")))
        }
    }
}

// ---- Asking a new phone, wherever it is in Qefto ---------------------------------------------------------------------------------------

/**
 * Once, on a phone that looks new: its cloud holds another phone. Said on the other sides in a pop-up, because nobody looks for
 * Switch on a phone they've just set up; on Switch itself the offer is the page.
 */
@Composable
internal fun PhoneWaits(shown: Boolean, go: (Destination) -> Unit) {
    val context = LocalContext.current
    val cloud = dev.nostafobic.qefto.rememberShownCloud()
    val phase by cloud.phase.collectAsState()
    val version by cloud.version.collectAsState()
    val phones by OldPhones.known.collectAsState()
    val back by remember { RestoreBook.state(context) }.collectAsState()
    val book by remember { SwitchBook.state(context) }.collectAsState()
    val fresh = remember { OldPhones.looksNew(context) }
    if (!fresh || book.setUp || back.id.isNotEmpty()) return
    LaunchedEffect(phase is CloudPhase.Ready, version) { if (phase is CloudPhase.Ready) OldPhones.refresh(context) }
    var said by rememberSaveable { mutableStateOf(false) }
    val phone = phones?.firstOrNull { it.id !in back.later } ?: return
    if (!shown || said) return
    GlassDialog({ said = true }, tr("Your {} is in this cloud", phone.label), actions = {
        GlassButton(tr("Have a look"), { said = true; go(Destination.Switch) }, kind = ButtonKind.Primary)
        GlassButton(tr("Not now"), { said = true; RestoreBook.update(context) { it.copy(later = it.later + phone.id) } }, kind = ButtonKind.Quiet)
    }) {
        QeftoText(tr("Switch can bring it back on this phone."), style = Qefto.type.body)
        Note(CopyKind.entries.mapNotNull { k -> phone.pieces[k.piece]?.takeIf { it.count > 0 }?.let { counted(k, it.count) } }.joinToString(" · "))
        Note(tr("It also waits in Switch › Restore."))
    }
}
