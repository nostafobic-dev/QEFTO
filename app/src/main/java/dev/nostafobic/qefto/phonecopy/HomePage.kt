package dev.nostafobic.qefto.phonecopy

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.BackgroundGuide
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.at
import dev.nostafobic.qefto.design.ButtonKind
import dev.nostafobic.qefto.design.ButtonRow
import dev.nostafobic.qefto.design.GlassButton
import dev.nostafobic.qefto.design.GlassDialog
import dev.nostafobic.qefto.design.GlassDivider
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.GlassPillButton
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.Note
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoIcon
import dev.nostafobic.qefto.design.QeftoRadius
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.SkeletonRow
import dev.nostafobic.qefto.design.Unfold
import dev.nostafobic.qefto.design.num
import dev.nostafobic.qefto.design.qeftoClickable
import dev.nostafobic.qefto.design.rememberReducedMotion
import dev.nostafobic.qefto.design.shortDayText
import dev.nostafobic.qefto.design.timeText
import dev.nostafobic.qefto.design.tipAnchor
import dev.nostafobic.qefto.design.told
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.ui.shell.Destination
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.QeftoPage

/** "1,204" in the language's digits. */
internal fun count(n: Int): String = num("%,d".format(java.util.Locale.US, n))

/** When something last was, in a few words: "today, 03:12", "yesterday, 03:12", "Dec 12". */
internal fun whenText(at: Long, now: Long = System.currentTimeMillis()): String {
    fun day(t: Long) = (t + java.util.TimeZone.getDefault().getOffset(t)).floorDiv(86_400_000L)
    return when (day(now) - day(at)) { 0L -> tr("today, {}", timeText(at)); 1L -> tr("yesterday, {}", timeText(at)); else -> dev.nostafobic.qefto.design.dayText(at) }
}

/**
 * Switch's Home (docs/v3/02-switch-home.md): if this phone were gone today, what would you lose? The phone between its six
 * words, the checkup and a copy right now; below it what it's doing (HomeCards.kt), what takes the room, the last seven nights,
 * and the two ways on. What's behind each thing is a tap away.
 */
@Composable
internal fun HomePage(known: Known?, book: SwitchState, go: (Destination) -> Unit, open: (String) -> Unit, /** Another phone in this cloud, on one that isn't set up. */ waits: OldPhone? = null, clean: (String, Boolean) -> Unit = { _, _ -> }) {
    val context = LocalContext.current
    val toast = LocalToast.current
    var anew by rememberSaveable { mutableStateOf(false) }
    var piece by rememberSaveable { mutableStateOf<Piece?>(null) }
    var nights by rememberSaveable { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    val kind by PhoneCopy.current.collectAsState()
    val going = rememberCopying()
    // Answered at once; the pass itself needs a moment to come to its end.
    var pausing by remember { mutableStateOf(false) }
    LaunchedEffect(going == null) { if (going == null) pausing = false }
    QeftoPage {
        LargeTitle(tr("Switch"), summary = remember(book.label) { listOf(book.label, SwitchBook.phoneLabel()).filter { it.isNotEmpty() }.distinct().joinToString(" · ") }, trailing = if (book.setUp) ({ KeptIn(book) { open(Inner.ACCOUNT) } }) else null)
        if (known == null) { GlassPanel { repeat(3) { SkeletonRow(it) } }; return@QeftoPage }
        val facts = Checkup.home(known, book)
        val says = Standing.say(facts, whenText(facts.lastRun, facts.now))
        GlassPanel(Modifier.tipAnchor("switch.phone", RoundedCornerShape(QeftoRadius.card))) {
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
                QeftoText(says.big, style = Qefto.type.title, modifier = Modifier.semantics { heading() })
                Note(if (waits != null && !facts.setUp && facts.telegram) tr("Your {} waits in the Restore tab.", waits.label) else says.small)
                says.also?.let { Marked(Mark.Not, it) }
            }
            // A tile fills once, when its copy has really arrived, and then stands still; the case closes last.
            val reduced = rememberReducedMotion()
            val parts = Piece.entries.associateWith { p -> animateFloatAsState(says.pieces[p]?.full ?: 0f, if (reduced) snap() else tween(700), label = p.key) }
            val rim = animateFloatAsState(if (says.closed) 1f else 0f, if (reduced) snap() else tween(900, delayMillis = if (says.closed) 400 else 0), label = "Case")
            PhoneAround(says.pieces, rim = { rim.value }, full = { parts.getValue(it).value }, open = if (facts.setUp && facts.telegram) ({ piece = it }) else null)
            val act: @Composable (HomeAct, Modifier) -> Unit = { a, m ->
                val first = a == says.acts.first()
                when (a) {
                    HomeAct.SetUp -> if (waits == null) GlassButton(tr("Set up"), { open(Inner.SETUP) }, m, kind = ButtonKind.Primary) else Column(m, verticalArrangement = Arrangement.spacedBy(QeftoSpace.s)) {
                        GlassButton(tr("Start a new copy"), { anew = true }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary)
                        GlassButton(tr("Bring back the {}", waits.label), { open(Inner.OFFER + waits.id) }, Modifier.fillMaxWidth())
                    }
                    HomeAct.Connect -> GlassButton(tr("Connect Telegram"), { go(Destination.Cloud) }, m, icon = R.drawable.ic_telegram, kind = ButtonKind.Primary)
                    HomeAct.Fix -> GlassButton(tr("Fix it"), { guide = true }, m, kind = ButtonKind.Primary)
                    HomeAct.Emergency -> GlassButton(if (facts.telegram) tr("Real emergency?") else tr("Make an emergency file instead"), { open(Inner.EMERGENCY) }, m)
                    HomeAct.Run -> if (going == null) GlassButton(tr("Back up now"), { copyNow(context, toast) }, m, icon = R.drawable.ic_backup)
                        else GlassButton(if (pausing) tr("Pausing") else tr("Pause"), { pausing = true; CameraBackup.pause(context) }, m, icon = R.drawable.ic_pause, enabled = !pausing)
                    HomeAct.Check -> GlassButton(tr("Check my phone"), { CheckRun.start(context); open(Inner.CHECK) }, m, icon = R.drawable.ic_shield, kind = if (first) ButtonKind.Primary else ButtonKind.Secondary)
                }
            }
            val acts = says.acts
            if (acts.size == 1) act(acts[0], Modifier.fillMaxWidth()) else if (!facts.telegram) acts.forEach { act(it, Modifier.fillMaxWidth()) } else ButtonRow { acts.forEach { act(it, Modifier.weight(1f)) } }
        }
        MakingRow { open(Inner.EMERGENCY) }
        if (facts.setUp && facts.telegram) {
            NowCard(known, book, going) { go(Destination.SwitchTransfers) }
            KeptCard(known.kept)
            NightsCard(book, facts.now) { nights = true }
            Ways(open)
        }
    }
    piece?.let { p -> known?.let { PieceSheet(p, it, book, go, open) { piece = null } } }
    if (nights) NightsSheet(book, kind == null && going == null) { nights = false }
    if (guide) BackgroundGuide { guide = false }
    if (anew && waits != null) CleanSheet(tr("A new copy for this {}", remember { SwitchBook.phoneLabel() }), waits, { drop -> anew = false; clean(waits.id, drop) }) { anew = false }
}

/** The account this phone is kept in, at the title's end: "@name", with a tap to where that's changed. */
@Composable
private fun KeptIn(book: SwitchState, open: () -> Unit) {
    val context = LocalContext.current
    val cloud = remember(book.account) { Cloud.of(context, SwitchBook.account(context, book)) }
    val profile by cloud.profile.collectAsState()
    val name = profile?.at() ?: tr("Telegram")
    // A long name gives way to the title.
    GlassPillButton(R.drawable.ic_telegram, if (name.length > 14) name.take(13) + "…" else name, open, Modifier.semantics { contentDescription = tr("Kept in {}. Change", name) })
}

// ---- The last seven nights ------------------------------------------------------------------------------------------------

/** Today, before its first check: it isn't a day on which nothing ran. */
private fun Night.still(today: Boolean) = today && !ran && why.isEmpty()

/** "41 photos, 6 calls", or why nothing came. */
internal fun nightText(n: Night, today: Boolean = false): String {
    if (n.still(today)) return tr("Nothing yet today")
    if (!n.ran) return if (n.why.isEmpty()) tr("Didn't run") else tr("Didn't run: {}", told(n.why))
    val brought = listOfNotNull(
        n.photos.takeIf { it > 0 }?.let { if (it == 1) tr("1 file") else tr("{} files", count(it)) },
        n.contacts.takeIf { it > 0 }?.let { if (it == 1) tr("1 contact") else tr("{} contacts", count(it)) },
        n.calls.takeIf { it > 0 }?.let { if (it == 1) tr("1 call") else tr("{} calls", count(it)) },
        n.messages.takeIf { it > 0 }?.let { if (it == 1) tr("1 message") else tr("{} messages", count(it)) },
        n.apps.takeIf { it > 0 }?.let { if (it == 1) tr("1 app") else tr("{} apps", count(it)) })
    return if (brought.isEmpty()) tr("Nothing new") else brought.joinToString(", ")
}

@Composable
private fun NightsCard(book: SwitchState, now: Long, open: () -> Unit) {
    val week = SwitchBook.week(book, now)
    if (week.isEmpty()) return
    val last = week.last().second
    val still = last.still(true)
    val over = if (still) week.dropLast(1) else week
    val good = over.count { it.second.ran }
    // Seven places from the start: the days to come are there, and dotted.
    val to = (1..7 - week.size).map { week.last().first + java.util.concurrent.TimeUnit.DAYS.toMillis(it.toLong()) }
    GlassPanel(Modifier.qeftoClickable(label = tr("The last {} days", week.size), shape = RoundedCornerShape(QeftoRadius.card), onClick = open), spacing = QeftoSpace.s) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            QeftoText(if (over.isEmpty()) tr("Tonight is the first night") else if (week.size == 1) tr("The first day") else tr("{} of {} days", good, over.size), Modifier.weight(1f), style = Qefto.type.headline)
            QeftoIcon(R.drawable.ic_chevron, null, size = 18.dp, tint = QeftoColors.Muted)
        }
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
            (week.mapIndexed { i, (at, n) -> at to if (i == week.lastIndex && still) null else n.ran } + to.map { it to null }).forEachIndexed { i, (at, ran) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs + 2.dp)) {
                    NightDot(ran)
                    QeftoText(shortDayText(at), style = Qefto.type.caption, color = if (i == week.lastIndex) QeftoColors.White else QeftoColors.Muted, maxLines = 1, textAlign = TextAlign.Center)
                }
            }
        }
        if (over.isNotEmpty()) Note(if (last.ran) tr("Today: {}", nightText(last)) else nightText(last, today = true))
    }
}

/** Solid: it ran. Hollow: it didn't. Dotted ([ran] null): that day is still to come. */
@Composable
private fun NightDot(ran: Boolean?) {
    val muted = QeftoColors.Muted
    Box(Modifier.size(12.dp).then(when (ran) {
        true -> Modifier.background(QeftoColors.Accent, CircleShape)
        false -> Modifier.border(1.5.dp, QeftoColors.Caution, CircleShape)
        null -> Modifier.drawBehind { val line = 1.5.dp.toPx(); drawCircle(muted, (size.minDimension - line) / 2f, style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(line, line * 1.5f)))) }
    }))
}

@Composable
private fun NightsSheet(book: SwitchState, free: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val week = SwitchBook.week(book)
    GlassDialog(close, tr("The last {} days", week.size), actions = { GlassButton(if (free) tr("Copy now") else tr("Copying"), { copyNow(context, toast); close() }, icon = R.drawable.ic_backup, enabled = free) }) {
        week.reversed().forEachIndexed { i, (at, n) ->
            if (i > 0) GlassDivider()
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
                NightDot(if (n.still(i == 0)) null else n.ran)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
                    QeftoText(when (i) { 0 -> tr("Today"); 1 -> tr("Yesterday"); else -> dev.nostafobic.qefto.design.namedDayText(at, year = false) }, style = Qefto.type.headline)
                    Note(nightText(n, today = i == 0))
                }
            }
        }
    }
}

// ---- What's behind each thing ------------------------------------------------------------------------------------------------

/** One thing's pop-up: how it stands, where it's from, and the one button that settles it. */
@Composable
internal fun PieceSheet(piece: Piece, known: Known, book: SwitchState, go: (Destination) -> Unit, open: (String) -> Unit, 
    /** From the checkup: photos kept somewhere Qefto can't look. */ elsewhere: (() -> Unit)? = null, close: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val facts = known.facts
    val says = Standing.say(facts, "").pieces.getValue(piece)
    val p = facts.pieces[piece] ?: PieceFacts()
    val kind = CopyKind.entries.firstOrNull { it.piece == piece }
    val ask = rememberAsk { got ->
        if (kind != null) SwitchBook.update(context) { it.copy(on = it.on + kind, out = it.out - piece) }
        if (kind in got) copyNow(context, toast) else toast.show(tr("Android didn't allow it. You can change that in Android's settings for Qefto."), error = true)
    }
    val allowed = kind == null || permission(kind)?.let { granted(context, it) } ?: true
    var stays by rememberSaveable { mutableStateOf(false) }
    if (stays) { StayingSheet { stays = false }; return }
    GlassDialog(close, piece.title, actions = {
        when {
            (piece == Piece.Photos || piece == Piece.Folders) && !known.files -> GlassButton(tr("Allow"), { close(); go(Destination.Files) }, kind = ButtonKind.Primary)
            piece == Piece.Photos || piece == Piece.Folders -> GlassButton(tr("Folder backup"), { close(); go(Destination.CloudSettings) }, icon = R.drawable.ic_backup)
            kind != null && PhoneCopy.sources.none { it.kind == kind } -> Unit
            kind == CopyKind.Apps && kind in book.on -> {
                val lost = known.apps.filter { it.missing && !it.out }
                if (lost.isNotEmpty()) GlassButton(if (lost.size == 1) tr("Save {}", lost[0].entry.label) else tr("Save the {} apps", lost.size), { close(); saveApps(context, toast, lost) }, kind = ButtonKind.Primary)
                GlassButton(tr("All apps"), { close(); go(Destination.SwitchApps) }, icon = R.drawable.ic_apps)
            }
            kind != null && (kind !in book.on || !allowed) -> GlassButton(if (allowed) tr("Turn on") else tr("Allow"), { ask(setOf(kind)) }, kind = ButtonKind.Primary)
            kind != null -> GlassButton(tr("Older copies"), { close(); open(Inner.COPIES + kind.key) }, icon = R.drawable.ic_history)
        }
        if (elsewhere != null && piece == Piece.Photos && known.files && says.full < 1f) GlassButton(tr("They're somewhere else"), { elsewhere(); close() })
        if (says.full < 1f && piece !in known.facts.cannot) {
            if (piece in book.out) GlassButton(tr("Count it again"), { SwitchBook.update(context) { it.copy(out = it.out - piece) }; close() }, kind = ButtonKind.Quiet)
            else GlassButton(tr("Leave out"), { SwitchBook.update(context) { it.copy(out = it.out + piece) }; close(); toast.show(tr("Left out. The checkup names it, and never counts it as safe.")) }, kind = ButtonKind.Quiet)
        }
    }) {
        Marked(says.mark, when {
            says.full >= 1f && piece == Piece.Folders -> if (known.counted.all { it.done }) tr("All {} folders are in your cloud", p.total) else tr("All {} folders are backed up", p.total)
            says.full >= 1f && p.total == 0 -> tr("There's nothing of this on the phone")
            says.full >= 1f -> tr("{} on this phone, all safe", count(p.total))
            piece in known.facts.cannot -> says.words
            piece in book.out -> tr("Left out")
            !allowed -> tr("Android hasn't allowed Qefto to read them")
            kind != null && p.last <= 0 && p.total > 0 -> tr("{} on this phone, none kept", count(p.total))
            piece == Piece.Apps && known.apps.any { it.missing && !it.out } -> known.apps.count { it.missing && !it.out }.let { if (it == 1) tr("1 not from a store, not saved") else tr("{} not from a store, not saved", it) }
            else -> says.words
        })
        if (!known.files && (piece == Piece.Photos || piece == Piece.Folders)) Note(tr("Qefto needs Android's All files access to look at your folders. The Files side asks for it."))
        when (piece) {
            Piece.Photos -> {
                known.photos.sortedByDescending { it.second }.forEachIndexed { i, (place, n) ->
                    if (i > 0) GlassDivider()
                    SourceRow(when (place) { PhoneFacts.CAMERA -> R.drawable.ic_photo; PhoneFacts.SCREENSHOTS -> R.drawable.ic_screenshot; PhoneFacts.DOWNLOADS -> R.drawable.ic_download; else -> R.drawable.ic_image }, told(place), n)
                }
                Note(tr("A photo is safe once the folder it's in is backed up. On a new phone they stay in the cloud, show at once, and come down when you ask."))
            }
            Piece.Folders -> {
                known.counted.forEachIndexed { i, f ->
                    if (i > 0) GlassDivider()
                    ThingRow(f.name, { Well(R.drawable.ic_folder) }, { Marked(if (f.kept) Mark.Safe else Mark.Not, when { f.kept || !f.on -> if (f.files == 1) tr("1 file") else tr("{} files", count(f.files)); else -> tr("{} left", count(f.others)) }) }) {
                        if (!f.on) GlassButton(tr("Turn on"), {
                            val settings = CameraBackup.settings(context)
                            CameraBackup.save(context, settings.withFolder(f.path, CloudAccounts.shownId(context))); CameraBackup.runNow(context)
                            toast.show(tr("{} will be backed up", f.name))
                        }, Modifier.semantics { contentDescription = tr("Turn on the backup of {}", f.name) })
                    }
                }
                known.counted.filter { it.on }.sumOf { it.files - it.safe - it.others }.let { n -> if (n > 0) Note(if (n == 1) tr("1 photo in them is still on its way. It's counted with Photos.") else tr("{} photos in them are still on their way. They're counted with Photos.", count(n))) }
            }
            Piece.Contacts -> ContactSources(allowed)
            Piece.Calls -> CallSources(allowed)
            Piece.Messages -> Note(tr("Android lets no other app read your messages, so they aren't in the copy and aren't counted. Before you erase this phone, think of them: they stay on it."))
            Piece.Apps -> AppSources(known.apps) { stays = true }
        }
    }
}

/** One place things are from, with its line icon and how many; [names] open under it. */
@Composable
internal fun SourceRow(icon: Int, name: String, n: Int, names: List<String> = emptyList()) {
    var shown by rememberSaveable(name) { mutableStateOf(false) }
    Unfold(shown, gap = QeftoSpace.s, above = {
        Row(Modifier.fillMaxWidth().then(if (names.isEmpty()) Modifier else Modifier.qeftoClickable(label = name, shape = RoundedCornerShape(QeftoRadius.chip)) { shown = !shown }),
            horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
            Well(icon)
            QeftoText(name, Modifier.weight(1f), style = Qefto.type.headline)
            QeftoText(count(n), style = Qefto.type.label, color = QeftoColors.Muted)
        }
    }) {
        names.take(NAMES).forEach { QeftoText(it, Modifier.padding(start = 52.dp), style = Qefto.type.callout, maxLines = 1) }
        if (names.size > NAMES) Note(tr("and {} more", count(names.size - NAMES)), modifier = Modifier.padding(start = 52.dp))
    }
}

private const val NAMES = 6

@Composable
private fun ContactSources(allowed: Boolean) {
    val context = LocalContext.current
    var from by remember { mutableStateOf<Map<ContactsFrom, List<String>>?>(null) }
    LaunchedEffect(allowed) { if (allowed) from = runCatching { ContactsCopy.sources(context) }.getOrNull() }
    val known = from ?: return
    ContactsFrom.entries.filter { it in known }.forEachIndexed { i, place ->
        if (i > 0) GlassDivider()
        SourceRow(place.icon, told(place.called), known.getValue(place).size, known.getValue(place).sortedBy { it.lowercase() })
    }
    val others = known.filterKeys { it != ContactsFrom.Google }.values.sumOf { it.size }
    if (ContactsFrom.Google in known && others > 0) Note(tr("On a new phone Google brings its own back. Qefto adds the other {}, so nobody is there twice.", count(others)))
}

/** The apps by where they come back from, those nobody gives back by name, and the way to what stays behind. */
@Composable
private fun AppSources(apps: List<AppState>, behind: () -> Unit) {
    val here = apps.filter { it.app != null }
    val stores = here.filter { it.entry.returns }.groupBy { Stores.name(it.entry.from) }.toList().sortedByDescending { it.second.size }
    stores.forEachIndexed { i, (store, some) ->
        if (i > 0) GlassDivider()
        ThingRow(if (store != null) tr("From {}", store) else tr("Came with the phone"), { Well(if (store != null) R.drawable.ic_apps else R.drawable.ic_phone) }, { val safe = some.count { it.safe }; Marked(if (safe == some.size) Mark.Safe else Mark.Not, if (safe == some.size) count(safe) else tr("{} of {}", count(safe), count(some.size))) })
    }
    val alone = here.filter { !it.entry.returns }.sortedBy { it.safe || it.out }
    alone.take(NAMES).forEach { a -> val (mark, words) = standing(a); GlassDivider(); ThingRow(a.entry.label, { AppFace(a.entry, a.app) }, { Marked(mark, words) }) }
    if (alone.size > NAMES) Note(tr("and {} more", count(alone.size - NAMES)))
    GlassDivider()
    ThingRow(tr("What stays behind"), { Well(R.drawable.ic_lock) }, { Note(tr("Logins and chats, without root.")) }, behind)
}

@Composable
private fun CallSources(allowed: Boolean) {
    val context = LocalContext.current
    var calls by remember { mutableStateOf<Triple<Int, Int, Int>?>(null) }
    LaunchedEffect(allowed) { if (allowed) calls = runCatching { CallsCopy.sources(context) }.getOrNull() }
    val (came, went, missed) = calls ?: return
    SourceRow(R.drawable.ic_call_in, tr("Incoming"), came); GlassDivider()
    SourceRow(R.drawable.ic_call_out, tr("Outgoing"), went); GlassDivider()
    SourceRow(R.drawable.ic_call_missed, tr("Missed"), missed)
}
