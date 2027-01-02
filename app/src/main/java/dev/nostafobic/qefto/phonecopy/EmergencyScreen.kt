package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.ShareDevice
import dev.nostafobic.qefto.Sharing
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudLockedException
import dev.nostafobic.qefto.cloud.RecoveryKey
import dev.nostafobic.qefto.cloud.canLock
import dev.nostafobic.qefto.cloud.named
import dev.nostafobic.qefto.design.ButtonKind
import dev.nostafobic.qefto.design.ButtonRow
import dev.nostafobic.qefto.design.ChoiceRow
import dev.nostafobic.qefto.design.GlassButton
import dev.nostafobic.qefto.design.GlassChoiceChip
import dev.nostafobic.qefto.design.GlassDialog
import dev.nostafobic.qefto.design.GlassDivider
import dev.nostafobic.qefto.design.GlassField
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.GlassProgress
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.Note
import dev.nostafobic.qefto.design.NoteUnder
import dev.nostafobic.qefto.design.PlainIconButton
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.SectionCard
import dev.nostafobic.qefto.design.SkeletonRow
import dev.nostafobic.qefto.design.ToggleRow
import dev.nostafobic.qefto.design.TransferRateNote
import dev.nostafobic.qefto.design.Unfold
import dev.nostafobic.qefto.design.ViewSwitch
import dev.nostafobic.qefto.design.dayText
import dev.nostafobic.qefto.design.latinDigits
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.num
import dev.nostafobic.qefto.design.told
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.senderName
import dev.nostafobic.qefto.ui.shell.Destination
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.QeftoPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The emergency file's pages (3.0.0, docs/v3/07-emergency-file.md): making one (what goes in, where to, the lock), how far it
 * is, what was made, and opening one on any phone. How it's written and read is in EmergencyFile.kt, EmergencyMaker.kt and
 * EmergencyOpen.kt.
 */

private fun size(context: Context, bytes: Long) = num(Formatter.formatShortFileSize(context, bytes))

/** What a choice weighs: null while it's being counted. */
internal class Weigh(val small: Long, val all: Long)

/** A place that was chosen: really where ([where]), what it's called, its address, and what's free there (-1: nobody says). */
internal class Chosen(val where: Where, val name: String, val target: String, val free: Long = -1)

// ---- Making one ------------------------------------------------------------------------------------------------------------------

/** The emergency file's page: what's going on with the one being made, the one that's ready, or the choice of a new one. */
@Composable
internal fun EmergencyPage(known: Known?, go: (Destination) -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val state by remember { EmergencyBook.state(context) }.collectAsState()
    val going by Emergency.current.collectAsState()
    DisposableEffect(Unit) { EmergencyWork.shown = true; Emergency.look(context); onDispose { EmergencyWork.shown = false } }
    // The one that was just made shows by itself; one from another day only after a tap.
    val came = remember { state.last?.id }
    var shown by rememberSaveable { mutableStateOf("") }
    val last = state.last
    LaunchedEffect(last?.id) { if (last != null && (last.id != came || !last.arrived)) shown = last.id }
    when {
        state.making != null -> MakingPage(state.making!!, going, back)
        last != null && shown == last.id -> MadePage(last, go, { shown = "" }) { shown = ""; back() }
        else -> ChoosePage(known, last, { shown = last?.id.orEmpty() }, go, back)
    }
}

/** Nobody waits longer than this for what the phone looks like. */
private const val SAYS_AFTER_MS = 2_000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChoosePage(known: Known?, last: MadeFile?, see: () -> Unit, go: (Destination) -> Unit, back: () -> Unit, /** Made up in tests. */ made: Weigh? = null) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var everything by rememberSaveable { mutableStateOf(false) }
    var round by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { round++; onPauseOrDispose { } }
    val files = remember(round) { EmergencyContent.files() }
    val weigh by produceState(made, files, round) { if (made == null) value = runCatching { weigh(context) }.getOrElse { if (it is CancellationException) throw it; null } ?: value }
    var where by rememberSaveable { mutableStateOf<Where?>(null) }
    var chosen by remember { mutableStateOf<Chosen?>(null) }
    val room by Sharing.room.collectAsState()
    val devices by Sharing.devices.collectAsState()
    var device by rememberSaveable { mutableStateOf("") }
    val account = remember { SwitchBook.account(context) }
    val can = remember { Cloud.of(context, account).canLock() }
    var cloud by rememberSaveable { mutableStateOf(can) }
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val need = weigh?.let { if (everything) it.all else it.small }
    val facts = known?.facts

    fun took(c: Chosen?) { chosen = c; where = c?.where ?: where }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { got ->
        val uri = got.data?.data ?: return@rememberLauncherForActivityResult
        val wanted = where ?: Where.Else
        scope.launch {
            val found = withContext(Dispatchers.IO) { TreeShelf(context, uri, "").let { s -> if (!s.works()) null else Drives.of(context, uri, wanted).let { (w, name) -> Chosen(w, name.ifEmpty { w.title }, uri.toString()) } } }
            if (found == null) toast.show(tr("Qefto can't write there. Choose another place."), error = true)
            else { took(found); if (found.where != wanted && !found.where.away) toast.show(if (found.where == Where.Phone) tr("That place is on this phone, not on a drive.") else tr("Qefto can't tell where that really is."), error = true) }
        }
    }
    /** What was tapped: a place Qefto reaches by itself is taken at once; for the others Android's picker opens. */
    fun choose(w: Where) {
        where = w; chosen = null
        when (w) {
            Where.Device -> Unit
            Where.Phone -> if (files) took(Chosen(w, w.title, EmergencyContent.root().path, Emergency.roomHere(EmergencyContent.root()))) else pick.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
            else -> {
                val drive = Drives.look(context).firstOrNull { it.where == w }
                if (drive?.folder != null) took(Chosen(w, drive.name, drive.folder.path, room(drive.folder)))
                else if (drive == null && w == Where.Card) toast.show(tr("There's no SD card in this phone."), error = true)
                else runCatching { pick.launch(drive?.ask ?: Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) }.onFailure { toast.show(tr("Android's folder picker didn't open."), error = true) }
            }
        }
    }
    val to = devices.firstOrNull { it.id == device } ?: devices.singleOrNull()
    val space = when { where == Where.Device -> Emergency.roomHere(context.noBackupFilesDir); else -> chosen?.free ?: -1 }
    val short = need != null && space in 0 until need
    val lock = cloud && can || first.length >= 8 && first == second
    val ready = !busy && lock && !short && (if (where == Where.Device) to != null else chosen != null)
    fun make() {
        busy = true
        scope.launch {
            val w = if (where == Where.Device) Chosen(Where.Device, to?.let { senderName(it.id, it.name) }.orEmpty(), "") else chosen!!
            val ok = Emergency.begin(context, Emergency.Want(everything, w.where, w.name, w.target, if (cloud && can) account else null, first.toCharArray(), to.takeIf { where == Where.Device }))
            first = ""; second = ""; busy = false
            if (!ok) { cloud = false; toast.show(tr("Your cloud's key isn't on this phone. Choose a passphrase of its own."), error = true) }
        }
    }
    // Every "no" is fine: what Android doesn't allow isn't in it, and the page of the made file says what is.
    val ask = rememberAsk { make() }

    // Said once, when it's known how Telegram is, and then left alone: it changed while it was being read (N-455).
    val usual = tr("A full copy you can hold in your hand, without Telegram.")
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(SAYS_AFTER_MS); waited = true }
    val says = remember(facts != null || waited) {
        if (facts?.hold == Hold.Slow) (if (facts.hours > 0) tr("Telegram needs about {} hours. A USB drive needs minutes.", facts.hours) else tr("Telegram is slow now. A USB drive needs minutes."))
        else usual.takeIf { facts != null || waited }
    }
    QeftoPage {
        LargeTitle(tr("Emergency file"), onBack = back, summary = says, room = usual)
        if (last != null) GlassPanel { ThingRow(tr("The last one"), { Well(last.where.icon) }, { Marked(if (last.safe) Mark.Safe else Mark.Not, "${dayText(last.at)}, ${last.place.ifEmpty { last.where.title }}") }, see) }
        val card = remember(round) { Drives.look(context).any { it.where == Where.Card } }
        SectionCard(tr("What goes in")) { Unfold(everything && (!files || card), above = {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
                ChoiceRow(R.drawable.ic_star, tr("Small and important"), listOf(weigh?.let { size(context, it.small) } ?: tr("Counting"), tr("Contacts, calls, the list of apps, and apps no store has")).joinToString(" · "), !everything, { everything = false })
                ChoiceRow(R.drawable.ic_phone, tr("Everything"), listOfNotNull(if (!files) null else weigh?.let { size(context, it.all) } ?: tr("Counting"), tr("Also all apps, photos and folders")).joinToString(" · "), everything, { everything = true })
            }
        }) {
            if (!files) {
                Note(tr("Qefto may not read this phone's files yet. Without that, photos and folders stay out."))
                GlassButton(tr("Allow"), { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))) } })
            } else Note(tr("What's on the SD card isn't in it."))
        } }
        SectionCard(tr("Where to")) { Unfold(where == Where.Device || short, above = {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
                listOf(Where.Usb, Where.Card, Where.Device, Where.Phone).forEach { w ->
                    val on = where == w && (chosen != null || w == Where.Device)
                    ChoiceRow(w.icon, w.title, when {
                        on && w != Where.Device -> listOfNotNull(chosen!!.name.takeIf { it != w.title }, chosen!!.free.takeIf { it >= 0 }?.let { tr("{} free", size(context, it)) }).joinToString(" · ").ifEmpty { null }
                        w == Where.Device -> tr("Through the Hub, as one file")
                        w == Where.Phone -> tr("On this phone it isn't safe yet")
                        else -> null
                    }, on, { choose(w) }, opens = w == Where.Usb || w == Where.Card)
                }
                // Picked, but really somewhere Qefto can't see into.
                if (where == Where.Else) ChoiceRow(Where.Else.icon, chosen?.name.orEmpty().ifEmpty { Where.Else.title }, tr("Qefto can't tell where that really is."), true, { pick.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) })
            }
        }) {
            if (where == Where.Device) {
                if (room == null || devices.isEmpty()) {
                    Note(if (room == null) tr("Start this phone's hub, or join another one, and connect the device that gets the file.") else tr("Nobody else is in the hub yet. Pair a device in Qefto › Hub; it shows here once it's connected."))
                    GlassButton(tr("Open the Hub"), { go(Destination.Hub) }, icon = R.drawable.ic_hub)
                } else FlowRow(horizontalArrangement = Arrangement.spacedBy(QeftoSpace.s), verticalArrangement = Arrangement.spacedBy(QeftoSpace.s)) {
                    devices.forEach { d: ShareDevice -> GlassChoiceChip(senderName(d.id, d.name), d.id == to?.id, { device = d.id }) }
                }
            }
            if (short) Marked(Mark.Not, tr("Needs {}, {} free", size(context, need ?: 0L), size(context, space)))
        } }
        GlassPanel { Unfold(!cloud || !can, above = {
            if (can) ToggleRow(tr("Lock with my cloud passphrase"), if (cloud) (if (CloudAccounts.all(context).size > 1) tr("The one that opens {} in Qefto. The recovery key works too.", remember { Cloud.of(context, account).named }) else tr("The one that opens your cloud in Qefto. The recovery key works too.")) else tr("You choose another one and type it twice. There's no recovery key then."), cloud, { cloud = it })
            else ThingRow(tr("Its own passphrase"), { Well(R.drawable.ic_lock) }, { Note(tr("It's the only way in. There's no recovery key.")) })
        }) {
            val differ = second.length >= first.length && second.isNotEmpty() && second != first
            Secret(first, { first = it.take(256) }, tr("Passphrase"))
            Note(if (first.isEmpty()) tr("At least 8 characters. A short sentence works well.") else strength(first), if (first.length < 8) QeftoColors.Muted else QeftoColors.Success)
            NoteUnder(if (differ) tr("The two don't match.") else "") { Secret(second, { second = it.take(256) }, tr("Type it again"), wrong = differ) }
        } }
        GlassButton(tr("Make the file"), { ask(setOf(CopyKind.Contacts, CopyKind.Calls)) }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, enabled = ready)
    }
}

private suspend fun weigh(context: Context): Weigh = withContext(Dispatchers.IO) {
    val small = EmergencyContent.small(context, "x").sumOf { it.size }
    Weigh(small, small + EmergencyContent.rest(context, "x").sumOf { it.size })
}

private fun strength(word: String) = when { word.length < 8 -> tr("Too short"); word.length < 12 -> tr("OK. Longer is stronger"); word.length < 16 -> tr("Good"); else -> tr("Strong") }

@Composable
private fun Secret(value: String, set: (String) -> Unit, label: String, wrong: Boolean = false) {
    var shown by rememberSaveable { mutableStateOf(false) }
    GlassField(value, set, Modifier.fillMaxWidth(), label = label, isError = wrong, visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        trailing = { PlainIconButton(R.drawable.ic_eye, if (shown) tr("Hide the passphrase") else tr("Show the passphrase"), { shown = !shown }, tint = if (shown) QeftoColors.White else QeftoColors.Muted) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
}

/** How far it is. It goes on without this page. */
@Composable
internal fun MakingPage(m: Making, g: Emergency.Going?, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sure by rememberSaveable { mutableStateOf(false) }
    val stopped = g?.stopped == true
    QeftoPage {
        LargeTitle(tr("Emergency file"), onBack = back, summary = m.place.ifEmpty { m.where.title })
        GlassPanel {
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
                QeftoText(when { stopped && g?.why == null -> tr("It stands still"); stopped -> tr("It stopped"); g == null || g.counting -> tr("Looking at what goes in"); g.reading -> tr("Reading it back and comparing"); else -> tr("Writing") }, Modifier.semantics { heading() }, style = Qefto.type.title)
                Note(when { stopped -> told(Emergency.words(g?.why)); g?.reading == true -> tr("So that it really opens when you need it."); m.where == Where.Usb || m.where == Where.Card -> tr("Leave it plugged in. You can use the phone meanwhile."); else -> tr("You can use the phone meanwhile.") })
            }
            GlassProgress(if (g == null || g.counting) (if (stopped) 0f else null) else if (g.of > 0) (g.done / g.of.toFloat()).coerceIn(0f, 1f) else 0f, Modifier.fillMaxWidth())
            if (g != null && !g.counting && g.of > 0) {
                Note(tr("{} of {}", size(context, g.done), size(context, g.of)))
                if (!stopped) TransferRateNote(g.reading, g.done, g.of)
            }
            if (stopped) ButtonRow {
                GlassButton(tr("Give it up"), { sure = true }, Modifier.weight(1f))
                GlassButton(tr("Go on"), { Emergency.goOn(context) }, Modifier.weight(1f), kind = ButtonKind.Primary)
            } else GlassButton(tr("Pause"), { Emergency.stop(context) }, Modifier.fillMaxWidth(), icon = R.drawable.ic_pause)
        }
    }
    if (sure) GlassDialog({ sure = false }, tr("Give this file up?"), actions = {
        ButtonRow {
            GlassButton(tr("Keep it"), { sure = false }, Modifier.weight(1f))
            GlassButton(tr("Delete it"), { sure = false; scope.launch { Emergency.giveUp(context) } }, Modifier.weight(1f), kind = ButtonKind.Danger)
        }
    }) { Note(tr("What was written of it is deleted. Nothing else in that place is touched.")) }
}

/** A file that's made: whether it's safe there, what's in it, and what's still to do. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MadePage(f: MadeFile, go: (Destination) -> Unit, again: () -> Unit, done: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val sending by Emergency.sending.collectAsState()
    val outgoing by Sharing.outgoing.collectAsState()
    val devices by Sharing.devices.collectAsState()
    val room by Sharing.room.collectAsState()
    var trying by rememberSaveable { mutableStateOf(false) }
    var dropping by rememberSaveable { mutableStateOf(false) }
    val row = outgoing.lastOrNull { it.batch == sending }
    val name = f.place.ifEmpty { f.where.title }
    QeftoPage {
        LargeTitle(tr("Emergency file"), onBack = done, summary = dayText(f.at))
        GlassPanel {
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
                QeftoText(when { f.where == Where.Device && !f.arrived -> if (row != null) tr("Sending it to {}", row.to.name) else tr("Ready to be sent"); f.where == Where.Phone -> tr("On this phone it isn't safe yet"); else -> tr("It's ready") }, Modifier.semantics { heading() }, style = Qefto.type.title)
                Marked(if (f.safe) Mark.Safe else Mark.Not, when {
                    f.where == Where.Device && !f.arrived -> row?.let { told(it.message).takeIf { m -> m.isNotEmpty() && !it.phase.active } } ?: tr("It counts once it has arrived there.")
                    f.where == Where.Phone -> tr("Copy it to another device before you erase this phone.")
                    f.where == Where.Else -> tr("Qefto can't tell where that really is. Keep one on a drive too.")
                    else -> tr("Made, read back and compared")
                })
                Note(when (f.where) {
                    Where.Usb -> tr("Take the drive out safely: first in Android's settings or its notification, then pull.")
                    Where.Card -> tr("Take the card out before you erase this phone.")
                    Where.Device -> if (f.arrived) tr("It's on {} now.", name) else tr("Somebody there has to accept it.")
                    Where.Phone -> tr("It's in the folder “{}”, at the top of this phone's storage.", f.name)
                    Where.Else -> tr("It's in the folder “{}”.", f.name)
                })
            }
            if (row != null && row.phase.active) GlassProgress(row.share, Modifier.fillMaxWidth())
            if (f.where == Where.Device && !f.arrived && row?.phase?.active != true) {
                if (room == null || devices.isEmpty()) GlassButton(tr("Open the Hub"), { go(Destination.Hub) }, Modifier.fillMaxWidth(), icon = R.drawable.ic_hub, kind = ButtonKind.Primary)
                else { QeftoText(tr("Send to"), style = Qefto.type.label); FlowRow(horizontalArrangement = Arrangement.spacedBy(QeftoSpace.s), verticalArrangement = Arrangement.spacedBy(QeftoSpace.s)) { devices.forEach { d -> GlassButton(senderName(d.id, d.name), { if (!Emergency.send(context, d.id)) toast.show(tr("It couldn't be sent. Is that device still in the hub?"), error = true) }, icon = R.drawable.ic_share) } } }
                GlassButton(tr("Delete it"), { dropping = true }, Modifier.fillMaxWidth(), kind = ButtonKind.Quiet)
            }
        }
        SectionCard(tr("What's in it")) {
            QeftoText(Piece.entries.mapNotNull { p -> f.counts[p]?.let { c -> inIt(p, c) } }.joinToString(" · "), style = Qefto.type.body)
            Note(listOf(size(context, f.bytes), if (f.cloud) tr("locked with your cloud passphrase") else tr("locked with its own passphrase")).joinToString(" · "))
            if (Piece.Contacts !in f.counts || Piece.Calls !in f.counts) Marked(Mark.Not, tr("Not in it: {}", listOf(Piece.Contacts, Piece.Calls).filter { it !in f.counts }.joinToString(", ") { it.title }))
            if (f.missed > 0) Marked(Mark.Not, if (f.missed == 1) tr("1 file couldn't be read and isn't in it") else tr("{} files couldn't be read and aren't in it", count(f.missed)))
        }
        GlassPanel {
            ThingRow(tr("Try the passphrase now"), { Well(R.drawable.ic_key) }, { Note(if (f.cloud) tr("A forgotten one is noticed today, not when you need it. The recovery key works too.") else tr("A forgotten one is noticed today, not when you need it. Nothing else opens it.")) }, { trying = true })
            GlassDivider()
            ThingRow(tr("Make a second one"), { Well(R.drawable.ic_duplicate) }, { Note(tr("A drive can break or get lost. It's encrypted, so nobody else can read it.")) }, again)
        }
        GlassButton(tr("Done"), done, Modifier.fillMaxWidth(), kind = ButtonKind.Primary)
    }
    if (trying) TrySheet(f) { trying = false }
    if (dropping) GlassDialog({ dropping = false }, tr("Delete this file?"), actions = {
        ButtonRow { GlassButton(tr("Keep it"), { dropping = false }, Modifier.weight(1f)); GlassButton(tr("Delete it"), { dropping = false; Emergency.drop(context) }, Modifier.weight(1f), kind = ButtonKind.Danger) }
    }) { Note(tr("It was never sent, so nothing of it is anywhere else.")) }
}

/** "8,214 photos", which stays on one line. */
private fun inIt(p: Piece, n: Int): String = counts(p, n).replace(' ', '\u00A0')
private fun counts(p: Piece, n: Int): String = when (p) {
    Piece.Photos -> if (n == 1) tr("1 photo") else tr("{} photos", count(n))
    Piece.Folders -> if (n == 1) tr("1 folder") else tr("{} folders", count(n))
    Piece.Contacts -> counted(CopyKind.Contacts, n); Piece.Calls -> counted(CopyKind.Calls, n); Piece.Messages -> counted(CopyKind.Messages, n); Piece.Apps -> counted(CopyKind.Apps, n)
}

/** The passphrase, tried on the lock the file was made with. Nothing is opened, and the letters are wiped. */
@Composable
private fun TrySheet(f: MadeFile, close: () -> Unit) {
    val toast = LocalToast.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var word by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    GlassDialog(close, tr("Try the passphrase now"), actions = {
        GlassButton(if (busy) tr("Testing") else tr("Test it"), {
            val typed = word.toCharArray(); busy = true
            scope.launch { wrong = !withContext(Dispatchers.Default) { Emergency.opens(context, typed) }; busy = false; word = ""; if (!wrong) { close(); toast.show(tr("That's it. It opens with this.")) } }
        }, kind = ButtonKind.Primary, enabled = word.isNotEmpty() && !busy)
    }) {
        QeftoText(if (f.cloud) tr("Type the one that opens your cloud.") else tr("Type the one you chose for this file."), style = Qefto.type.body)
        NoteUnder(if (wrong) tr("That isn't it. Nothing is locked; try again.") else "") { Secret(word, { word = it; wrong = false }, tr("Passphrase")) }
    }
}

/** The way to it from Switch's settings and from a reset: when the last one was made, and whether that one counts. */
@Composable
internal fun EmergencyRow(open: () -> Unit) {
    val context = LocalContext.current
    val state by remember { EmergencyBook.state(context) }.collectAsState()
    val last = state.last
    ThingRow(tr("Emergency file"), { Well(R.drawable.ic_usb) }, {
        if (state.making != null) Note(tr("Being made now"))
        else if (last != null) Marked(if (last.safe) Mark.Safe else Mark.Not, "${dayText(last.at)}, ${last.place.ifEmpty { last.where.title }}")
        else Note(tr("A full copy on a drive of your own, for when Telegram is slow or can't be reached."))
    }, open)
}

/** On Home while one is being made, or stands still. */
@Composable
internal fun MakingRow(open: () -> Unit) {
    val context = LocalContext.current
    val state by remember { EmergencyBook.state(context) }.collectAsState()
    if (state.making == null) return
    val going by Emergency.current.collectAsState()
    val g = going
    GlassPanel { ThingRow(tr("Emergency file"), { Well(R.drawable.ic_usb) }, {
        if (g == null || g.stopped) Marked(Mark.Not, told(Emergency.words(g?.why))) else Note(if (g.counting || g.of <= 0) tr("Looking at what goes in") else if (g.reading) tr("Reading it back, {}%", g.done * 100 / g.of) else tr("Writing, {}%", g.done * 100 / g.of))
    }, open) }
}

// ---- Opening one --------------------------------------------------------------------------------------------------------------------

/** What the check said, with the phone in it: the plan, before anything is written. */
internal class Plan(val ticket: String, val phone: OldPhone, val at: Long, val whole: Boolean, val health: Health, val answer: EmergencyNotes.Answer, /** What can't come back, by kind. */ val lost: Map<Piece, Int>, val missed: Int)

internal object EmergencyCheck {
    /** One line on how it is, and whether that's good. */
    fun says(o: Plan): Pair<Mark, String> = when {
        o.health.missing.isNotEmpty() -> Mark.Not to (if (o.health.missing.size == 1) tr("Piece {} is missing", o.health.missing[0]) else tr("{} pieces are missing", o.health.missing.size))
        o.health.hurt.isNotEmpty() -> Mark.Not to (if (o.health.hurt.size == 1) tr("Piece {} is damaged or was changed", o.health.hurt[0]) else tr("{} pieces are damaged or were changed", o.health.hurt.size))
        !o.whole -> Mark.Not to tr("It was never finished. What's in it can come back.")
        !o.health.all -> Mark.Not to tr("Not checked to the end. Each thing is checked as it comes back.")
        o.answer.match == EmergencyNotes.Match.Other -> Mark.Not to tr("It opens, but it isn't quite the file you finished that day.")
        o.answer.match == EmergencyNotes.Match.Same -> Mark.Safe to tr("This is the file you made that day. Nothing is missing.")
        else -> Mark.Safe to tr("Complete. It can't be compared with your cloud right now.")
    }

    /** What's lost with the broken pieces, in a few words; empty where nothing is. */
    fun lost(o: Plan): String = if (o.lost.isEmpty()) (if (o.health.whole) "" else tr("Nothing of it is lost."))
        else tr("Lost: {}. The rest can come back.", o.lost.entries.joinToString(", ") { (p, n) -> if (p == Piece.Contacts || p == Piece.Calls) p.title else if (p == Piece.Folders) (if (n == 1) tr("1 file") else tr("{} files", count(n))) else counts(p, n) })

    fun kinds(list: EmergencyFile.Listing, lost: Set<Int>): Map<Piece, Int> = lost.map { list.items[it] }.groupingBy { i -> when (i.kind) {
        EmergencyFile.CONTACTS -> Piece.Contacts; EmergencyFile.CALLS -> Piece.Calls; EmergencyFile.APPS, EmergencyFile.APP -> Piece.Apps
        else -> if (EmergencyContent.picture(i.name)) Piece.Photos else Piece.Folders } }.eachCount()
}

/** Restore › Open an emergency file: where it is, its passphrase, the check, then the plan. Nothing is written before the last. */
@Composable
internal fun OpenPage(book: SwitchState, go: (Destination) -> Unit, begun: () -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var several by remember { mutableStateOf<List<Pair<String, Address>>>(emptyList()) }
    var found by remember { mutableStateOf<Pair<Address, EmergencyFile.Found>?>(null) }
    var checking by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var plan by remember { mutableStateOf<Plan?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var skip by remember { mutableStateOf<() -> Unit>({}) }
    var held by remember { mutableStateOf("") }
    /** Away without bringing anything back: the file is closed again. One a phone comes back from stays open. */
    fun close() { if (held.isNotEmpty() && RestoreBook.get(context).file != held) EmergencyOpen.close(context, held); held = "" }
    fun leave() { job?.cancel(); close(); runCatching { found?.second?.shelf?.close() }; found = null; plan = null; checking = null; busy = false; error = "" }
    DisposableEffect(Unit) { onDispose { close() } }

    fun look(a: Address) { error = ""; scope.launch {
        busy = true
        try { found = a to withContext(Dispatchers.IO) { EmergencyFile.find(a.shelf(context)) }; several = emptyList() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = told(wrong((e as? EmergencyException)?.why)) }
        busy = false
    } }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            busy = true; error = ""
            val some = withContext(Dispatchers.IO) { runCatching { Drives.finds(context, uri) }.getOrNull() }?.map { (name, _) -> name to Address(Address.TREE, uri.toString(), name) }
            busy = false
            when { some == null -> error = told(wrong(EmergencyException.Why.Gone)); some.isEmpty() -> error = told(wrong(EmergencyException.Why.NotOne)); some.size == 1 -> look(some[0].second); else -> several = some }
        }
    }
    val zip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) look(Address(Address.ZIP, uri.toString())) }

    fun unlock(key: (EmergencyFile.Lock) -> ByteArray) { val (a, f) = found ?: return; error = ""; busy = true; job = scope.launch {
        try {
            val open = withContext(Dispatchers.Default) { key(f.lock) }
            val (ticket, place) = withContext(Dispatchers.IO) {
                val ticket = EmergencyOpen.ticket(context, a, open)
                held = ticket
                ticket to EmergencyPlace(EmergencyFile.open(f, open)).also { EmergencyOpen.hold(ticket, it); open.fill(0) }
            }
            busy = false; checking = 0L to place.reader.list.bytes
            val list = place.reader.list
            fun done(h: Health) { plan = Plan(ticket, place.phone(), list.at, list.whole, h, EmergencyNotes.compare(EmergencyNotes.known(context), list, place.reader.sha), EmergencyCheck.kinds(list, h.lost), list.missed); checking = null }
            skip = { job?.cancel(); job = scope.launch { runCatching { withContext(Dispatchers.IO) { place.reader.look() } }.onSuccess { done(it) }.onFailure { e -> error = told(wrong((e as? EmergencyException)?.why)); checking = null } } }
            var last = 0L
            done(withContext(Dispatchers.IO) { place.reader.check { n, of -> if (n - last > 4_000_000 || n == of) { last = n; checking = n to of } } })
        } catch (e: CancellationException) { throw e } catch (e: CloudLockedException) { error = tr("That isn't it. Nothing is locked; try again.") } catch (e: Exception) { error = told(wrong((e as? EmergencyException)?.why)) }
        busy = false
        if (plan == null) checking = null
    } }

    val ready = plan
    val step = when { ready != null -> 3; checking != null -> 2; found != null -> 1; else -> 0 }
    BackHandler(step > 0) { leave() }
    if (ready != null) { OfferPage(ready.phone, book.setUp, go, {}, begun, { leave() }, file = ready); return }
    QeftoPage {
        LargeTitle(tr("Open an emergency file"), onBack = { if (step == 0) back() else leave() })
        when (step) {
            0 -> {
                NoteUnder(error) { GlassPanel {
                    ThingRow(tr("A folder"), { Well(R.drawable.ic_folder) }, { Note(tr("On a USB drive, an SD card or this phone. Choose “Qefto emergency…”, or the drive it's on.")) }, { if (!busy) runCatching { folder.launch(null) } })
                    GlassDivider()
                    ThingRow(tr("One .zip file"), { Well(R.drawable.ic_archive) }, { Note(tr("As another device sent it.")) }, { if (!busy) runCatching { zip.launch(arrayOf("application/zip", "application/octet-stream")) } })
                } }
                if (several.isNotEmpty()) SectionCard(tr("Which one?")) { several.forEachIndexed { i, (name, a) -> if (i > 0) GlassDivider(); ThingRow(name, { Well(R.drawable.ic_shield) }, onClick = { look(a) }) } }
                GlassPanel { ThingRow(tr("It works without the internet"), { Well(R.drawable.ic_wifi) }, { Note(tr("Every piece is checked, and you see what's in it before anything is written here.")) }) }
            }
            1 -> UnlockCard(found!!.second.lock.cloud, error, busy, { word -> unlock { try { it.open(word) } finally { word.fill(' ') } } }, { secret -> unlock { it.openWithRecovery(secret) } })
            else -> GlassPanel {
                val (n, of) = checking ?: (0L to 1L)
                QeftoText(tr("Checking every piece"), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = Qefto.type.title)
                Note(tr("Nothing is written on this phone yet."))
                GlassProgress(if (of > 0) n / of.toFloat() else null, Modifier.fillMaxWidth())
                Note(tr("{} of {}", size(context, n), size(context, of)))
                TransferRateNote("check", n, of)
                GlassButton(tr("Skip the check"), { skip() }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun UnlockCard(cloud: Boolean, error: String, busy: Boolean, open: (CharArray) -> Unit, recover: (ByteArray) -> Unit) = GlassPanel {
    var word by remember { mutableStateOf("") }
    var byKey by rememberSaveable { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var typo by remember { mutableStateOf(false) }
    QeftoText(if (cloud) tr("It's locked with a cloud passphrase") else tr("It has its own passphrase"), Modifier.semantics { heading() }, style = Qefto.type.title)
    Note(if (cloud) tr("The one that opened the cloud when this file was made.") else tr("The one that was chosen when this file was made."))
    ViewSwitch(byKey, label = "Unlock", forward = { _, to -> to }) { key -> Column(verticalArrangement = Arrangement.spacedBy(QeftoSpace.m)) {
        if (!key) {
            NoteUnder(error) { Secret(word, { word = it }, tr("Passphrase"), wrong = error.isNotEmpty()) }
            GlassButton(if (busy) tr("Opening") else tr("Open"), { open(word.toCharArray()); word = "" }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, enabled = word.isNotEmpty() && !busy)
            if (cloud) GlassButton(tr("Use my recovery key"), { byKey = true }, Modifier.fillMaxWidth(), icon = R.drawable.ic_key, kind = ButtonKind.Link)
        } else {
            NoteUnder(if (typo) tr("That recovery key has a typo. It's 32 letters and digits.") else error) {
                GlassField(code, { code = latinDigits(it).uppercase().take(48); typo = false }, Modifier.fillMaxWidth(), label = tr("Recovery key"), placeholder = "XXXX-XXXX-XXXX-…",
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false), textStyle = Qefto.type.body.copy(fontFamily = FontFamily.Monospace))
            }
            GlassButton(if (busy) tr("Opening") else tr("Open"), { RecoveryKey.parse(code)?.let(recover) ?: run { typo = true } }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, enabled = code.length >= 32 && !busy)
            GlassButton(tr("Use my passphrase"), { byKey = false }, Modifier.fillMaxWidth(), icon = R.drawable.ic_key, kind = ButtonKind.Link)
        }
    } }
}

/** Why it can't be opened, in words to tell. */
internal fun wrong(why: EmergencyException.Why?): String = when (why) {
    EmergencyException.Why.NotOne -> msg("There's no emergency file in that place.")
    EmergencyException.Why.Newer -> msg("This file was made by a newer Qefto. Update Qefto here first.")
    EmergencyException.Why.Damaged -> msg("Both of its lists are damaged, so nobody can tell what's in it.")
    EmergencyException.Why.Squeezed -> msg("This .zip was packed anew. Unpack it, then choose the folder.")
    EmergencyException.Why.Gone -> msg("The drive isn't there any more.")
    else -> msg("It can't be read.")
}
