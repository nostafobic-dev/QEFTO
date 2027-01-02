package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.opensWith
import dev.nostafobic.qefto.design.ButtonKind
import dev.nostafobic.qefto.design.ButtonRow
import dev.nostafobic.qefto.design.GlassButton
import dev.nostafobic.qefto.design.GlassDialog
import dev.nostafobic.qefto.design.GlassDivider
import dev.nostafobic.qefto.design.GlassField
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.Note
import dev.nostafobic.qefto.design.NoteUnder
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoIcon
import dev.nostafobic.qefto.design.QeftoRadius
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.SectionCard
import dev.nostafobic.qefto.design.Unfold
import dev.nostafobic.qefto.design.WordsAndButton
import dev.nostafobic.qefto.design.qeftoClickable
import dev.nostafobic.qefto.design.rememberReducedMotion
import dev.nostafobic.qefto.design.tightScreen
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.files.AppBackup
import dev.nostafobic.qefto.files.InstalledApp
import dev.nostafobic.qefto.ui.shell.Destination
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.QeftoPage
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** "Check my phone" (docs/v3/03-checkup.md): the light walks once past everything, then the phone becomes the top of the answer, worst first. */
@Composable
internal fun CheckPage(known: Known?, book: SwitchState, go: (Destination) -> Unit, open: (String) -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val going by CheckRun.current.collectAsState()
    val looked by CheckRun.last.collectAsState()
    // An answer that's there already is shown as it is: coming back from a page behind it isn't a new checkup.
    val calm = rememberReducedMotion()
    val walk = remember { val l = CheckRun.last.value; if (l != null && known != null) answered(context, known, book, l, calm) else Walk(calm = calm) }
    // After the app was closed meanwhile there's no answer to show: it looks again.
    LaunchedEffect(Unit) { if (CheckRun.last.value == null && CheckRun.current.value == null) CheckRun.start(context) }
    DisposableEffect(Unit) { onDispose { CheckRun.stop() } }
    QeftoPage {
        LargeTitle(tr("Check my phone"), onBack = back)
        CheckBody(walk, known, book, looked, going, go, open)
    }
}

/** How every step stands now, from the checks as the answer shows them. */
private fun stands(context: Context, known: Known, book: SwitchState, looked: Looked): Map<Step, Stand> =
    Step.plan(Checkup.plan(looked)).associateWith { CheckRun.stand(context, it, known, looked, maxOf(looked.at, known.facts.now), book) }

/** A walk that's over, for an answer that's there. */
private fun answered(context: Context, known: Known, book: SwitchState, looked: Looked, calm: Boolean): Walk =
    stands(context, known, book, looked).let { Walk(it.keys.toList(), it, over = true, calm = calm) }

/** The answer alone. */
@Composable
internal fun AnswerCards(known: Known, book: SwitchState, looked: Looked, go: (Destination) -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    val calm = rememberReducedMotion()
    CheckBody(remember { answered(context, known, book, looked, calm) }, known, book, looked, null, go, open)
}

/** The card with the phone, from the first light to the answer, and what comes below it. */
@Composable
internal fun CheckBody(walk: Walk, known: Known?, book: SwitchState, looked: Looked?, going: CheckRun.Going?, go: (Destination) -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    val answer = if (walk.answering && known != null && looked != null) rememberAnswer(known, book, looked, go, open) else null
    val stands = if (answer != null && known != null && looked != null) remember(known, book, looked) { stands(context, known, book, looked) } else going?.at.orEmpty()
    val now by rememberUpdatedState(Triple(going?.steps.orEmpty(), stands, known != null && looked != null))
    LaunchedEffect(walk) { walk.go { now } }
    LaunchedEffect(Unit) { CheckRun.meetWhatsApp(context) }
    // Settled since: its tile goes on filling.
    if (answer != null) LaunchedEffect(stands) { walk.settle(stands) }
    CheckCard(walk, stands, answer)
    val walking by remember(walk) { derivedStateOf { walk.v < 0.25f } }
    Box {
        answer?.let { a -> Column(Modifier.graphicsLayer { alpha = soft(0.7f, 1f, walk.v) }, verticalArrangement = Arrangement.spacedBy(QeftoSpace.l)) { a.rest() } }
        if (walking) Note(tr("Qefto goes through this phone piece by piece and compares it with your copy. It only looks, and changes nothing."),
            modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = 1f - soft(0f, 0.2f, walk.v) })
    }
    answer?.popUps?.invoke()
}

/** What the card needs of the answer: its [top] beside the phone, its [rows], and the cards and pop-ups of the page around it. */
private class AnswerParts(val answer: Answer, val top: @Composable () -> Unit, val rows: List<@Composable () -> Unit>, val rest: @Composable () -> Unit, val popUps: @Composable () -> Unit)

/** How tall a unit of the phone is while it's being checked: as big as fits on this screen with its words. */
@Composable
private fun walkUnit(): Dp = ((LocalConfiguration.current.screenHeightDp - 430) / 24.2f).coerceIn(11f, 15.4f).dp
/** And above the answer, or in its middle when nothing is open. */
private const val SMALL_UNIT = 5.7f
private const val GOOD_UNIT = 10f

/**
 * One card for all of it, so nothing is swapped: first the phone with the light and, under it, what's being checked; then the phone
 * goes to the upper left, the answer stands beside it and its rows come up below. Where nothing is open it stays in the middle.
 */
@Composable
private fun CheckCard(walk: Walk, stands: Map<Step, Stand>, answer: AnswerParts?) {
    val reduced = walk.calm
    val unit = walkUnit()
    val good = answer?.answer?.open?.isEmpty() == true
    // While it walks the line is the theme's; it stays so only where everything is safe.
    val gold = animateFloatAsState(if (answer == null || answer.answer.good) 1f else 0f, if (reduced) snap() else tween(500), label = "Case")
    val stood by remember(walk) { derivedStateOf { walk.v >= 1f } }
    val middle = animateFloatAsState(if (good) 1f else 0f, if (reduced || !stood) snap() else tween(500, easing = FastOutSlowInEasing), label = "Middle")
    val worded by remember(walk) { derivedStateOf { walk.v < 0.25f } }
    GlassPanel {
        Layout(content = {
            WalkFigure(walk, stands, unit) { gold.value }
            Box { if (worded) WalkWords(walk, stands) }
            Box(Modifier.graphicsLayer { alpha = soft(0.46f, 0.78f, walk.v) * abs(2f * middle.value - 1f); translationX = (1f - soft(0.42f, 0.84f, walk.v)) * 14.dp.toPx() * (1f - middle.value); compositingStrategy = CompositingStrategy.ModulateAlpha }) { answer?.top?.invoke() }
            Column(verticalArrangement = Arrangement.spacedBy(QeftoSpace.m)) {
                val rows = answer?.rows.orEmpty()
                // One after another, the last one still at home when the phone is.
                val step = minOf(0.055f, 0.22f / (rows.size - 1).coerceAtLeast(1))
                rows.forEachIndexed { k, row -> Column(Modifier.graphicsLayer { val a = soft(0.5f + k * step, 0.78f + k * step, walk.v); alpha = a; translationY = (1f - a) * 16.dp.toPx(); compositingStrategy = CompositingStrategy.ModulateAlpha }, verticalArrangement = Arrangement.spacedBy(QeftoSpace.m)) { row() } }
            }
        }) { (figure, words, top, rows), c ->
            val wide = c.maxWidth
            val gap = QeftoSpace.m.roundToPx()
            val phone = figure.measure(Constraints())
            val under = words.measure(Constraints(minWidth = wide, maxWidth = wide))
            val small = SMALL_UNIT / unit.value
            val big = GOOD_UNIT / unit.value
            val m = middle.value
            val beside = (phone.width * small).toInt() + QeftoSpace.s.roundToPx()
            val says = top.measure((if (good) wide else wide - beside).let { Constraints(minWidth = it, maxWidth = it) })
            val list = rows.measure(Constraints(minWidth = wide, maxWidth = wide))
            val below = if (list.height > 0) gap + list.height else 0
            val head = maxOf((phone.height * small).toInt(), says.height)
            val e = soft(0f, 0.6f, walk.v)
            val tall = mix((phone.height + gap + under.height).toFloat(), mix((head + below).toFloat(), phone.height * big + gap + says.height + below, m), e).roundToInt()
            layout(wide, tall) {
                val scale = mix(1f, mix(small, big, m), e)
                val to = mix(0f, (wide - phone.width * big) / 2f, m)
                phone.placeWithLayer(mix((wide - phone.width) / 2f, to, e).roundToInt(), mix(0f, mix((head - phone.height * small) / 2f, 0f, m), e).roundToInt()) { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0f) }
                under.place(0, phone.height + gap)
                if (good) says.place(0, (phone.height * big).roundToInt() + gap) else says.place(beside, (head - says.height) / 2)
                list.place(0, tall - list.height)
            }
        }
    }
}

/** What the light is on: one after another, each coming up as the one before it leaves. */
@Composable
private fun WalkWords(walk: Walk, stands: Map<Step, Stand>) {
    val at by remember(walk) { derivedStateOf { walk.at } }
    val now = walk.steps.getOrNull(at)
    Box(Modifier.fillMaxWidth().clearAndSetSemantics { if (now != null) { contentDescription = "${now.title}. ${tr("{} of {} checked", at, walk.n)}"; liveRegion = LiveRegionMode.Polite } }) {
        // All of them are laid out, so the card keeps its height whichever is the longest; also in the moment before it's known which there are.
        walk.steps.ifEmpty { Step.entries }.forEachIndexed { j, step ->
            Column(Modifier.fillMaxWidth().graphicsLayer { val (seen, off) = walk.word(j); alpha = seen; translationY = off.dp.toPx(); compositingStrategy = CompositingStrategy.ModulateAlpha }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
                QeftoText(step.title, style = Qefto.type.title, textAlign = TextAlign.Center)
                val stand = stands[step] ?: Stand()
                val n by remember(stand) { derivedStateOf { if (stand.of > 0) walk.count(j, stand) else 0 } }
                val doing = step.check.doing
                QeftoText(when {
                    walk.waits && j == at && step.asks && stand.mark == null -> tr("Waiting for Telegram to answer")
                    stand.of > 0 && "{}" in doing -> tr(doing, count(n), count(stand.of))
                    stand.mark != null && stand.words.isNotEmpty() -> stand.words
                    "{}" in doing -> ""
                    else -> tr(doing)
                }, Modifier.heightIn(min = with(LocalDensity.current) { (Qefto.type.callout.lineHeight * 2).toDp() }), style = Qefto.type.callout, color = QeftoColors.Muted, textAlign = TextAlign.Center)
            }
        }
    }
}

private const val OPEN_SHOWN = 7

@Composable
private fun rememberAnswer(known: Known, book: SwitchState, looked: Looked, go: (Destination) -> Unit, open: (String) -> Unit): AnswerParts {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val status by CameraBackup.status.collectAsState()
    val copying by PhoneCopy.current.collectAsState()
    val checks = remember(known, book, looked) { CheckRun.checks(context, known, looked, maxOf(looked.at, known.facts.now), book) }
    val a = remember(checks) { Checkup.answer(checks) }
    LaunchedEffect(a) { CheckRun.keep(context, a) }
    // A copy that arrived is read back at once, so its line settles by itself.
    val copied = CopyKind.entries.map { book.kinds[it]?.at ?: 0L }
    var seen by rememberSaveable { mutableStateOf(copied.joinToString()) }
    LaunchedEffect(copied) { if (seen != copied.joinToString()) { seen = copied.joinToString(); CheckRun.again(context, CheckId.People) } }
    var sheet by rememberSaveable { mutableStateOf<CheckId?>(null) }
    var piece by rememberSaveable { mutableStateOf<Piece?>(null) }
    var stays by rememberSaveable { mutableStateOf(false) }
    var more by rememberSaveable { mutableStateOf(false) }
    var trying by remember { mutableStateOf(false) }
    val ask = rememberAsk { got ->
        if (got.isEmpty()) toast.show(tr("Android didn't allow it. You can change that in Android's settings for Qefto."), error = true)
        else { SwitchBook.update(context) { s -> s.copy(on = s.on + got, out = s.out - got.map { it.piece }.toSet()) }; copyNow(context, toast) }
    }
    fun turnOn(path: String, name: String) {
        CameraBackup.save(context, CameraBackup.settings(context).withFolder(path, CloudAccounts.shownId(context))); CameraBackup.runNow(context)
        toast.show(tr("{} will be backed up", name))
    }
    val settle: (Check) -> Unit = { c ->
        when (c.fix) {
            Fix.BackUp, Fix.Copy -> copyNow(context, toast)
            Fix.Save -> saveApps(context, toast, known.apps.filter { it.missing && !it.out })
            Fix.TurnOn -> when (c.id) {
                CheckId.People -> ask(setOf(CopyKind.Contacts, CopyKind.Calls).filterTo(LinkedHashSet()) { it.piece !in book.out })
                else -> known.folders.firstOrNull { !it.on && it.whatsapp == (c.id == CheckId.WhatsApp) }?.let { turnOn(it.path, it.name) }
            }
            Fix.Again -> { trying = true; scope.launch { try { CheckRun.again(context, c.id) } finally { trying = false } } }
            else -> if (c.id.pieces.isNotEmpty()) piece = c.id.pieces.first() else sheet = c.id
        }
    }
    val detail: (Check) -> Unit = { c -> if (c.id.pieces.isEmpty()) sheet = c.id else piece = c.id.pieces.firstOrNull { it !in book.out && Standing.part(known.facts, it) < 1f } ?: c.id.pieces.first() }
    val middle = if (a.open.isEmpty()) TextAlign.Center else TextAlign.Start
    val top: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
            QeftoText(a.big, Modifier.fillMaxWidth().semantics { heading() }, style = Qefto.type.title, textAlign = middle)
            QeftoText(a.small, Modifier.fillMaxWidth(), style = Qefto.type.callout, color = QeftoColors.Muted, textAlign = middle)
        }
    }
    val rows = ArrayList<@Composable () -> Unit>()
    val shown = if (more) a.open else a.open.take(OPEN_SHOWN)
    shown.forEach { c -> rows += {
        GlassDivider()
        val busy = c.fix == Fix.Again && trying || (c.fix == Fix.BackUp || c.fix == Fix.Copy || c.fix == Fix.Save) && (status.running || copying != null)
        WordsAndButton(150.sp, QeftoSpace.s, {
            Row(Modifier.fillMaxWidth().qeftoClickable(label = "${c.id.title}: ${c.words}", shape = RoundedCornerShape(QeftoRadius.chip)) { detail(c) }.heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
                Sign(c.id)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) { QeftoText(c.id.title, style = Qefto.type.headline); Marked(c.mark, c.words) }
            }
        }) {
            c.fix?.let { f -> GlassButton(if (busy) tr("Working") else f.title, { settle(c) }, Modifier.semantics { contentDescription = "${f.title}: ${c.id.title}" }, kind = ButtonKind.Chip, enabled = !busy) }
        }
    } }
    rows += {
        if (a.open.size > shown.size) GlassButton(tr("{} more", a.open.size - shown.size), { more = true }, Modifier.fillMaxWidth(), kind = ButtonKind.Quiet)
        val since = (known.facts.pieces[Piece.Photos]?.total ?: 0) - looked.photos
        QeftoText(when { since == 1 -> tr("Checked {}. 1 new photo since", whenText(looked.at)); since > 1 -> tr("Checked {}. {} new photos since", whenText(looked.at), count(since)); else -> tr("Checked {}. New photos make this answer old.", whenText(looked.at)) },
            Modifier.fillMaxWidth(), style = Qefto.type.callout, color = QeftoColors.Muted, textAlign = middle)
    }
    return AnswerParts(a, top, rows, rest = { Rest(a, context, detail, open) { stays = true } }) {
        sheet?.let { id -> checks.firstOrNull { it.id == id }?.let { CheckSheet(it, book, looked) { sheet = null } } }
        piece?.let { p -> PieceSheet(p, known, book, go, open, elsewhere = { SwitchBook.update(context) { s -> s.copy(checked = s.checked.copy(said = s.checked.said + ("photos" to System.currentTimeMillis()))) } }) { piece = null } }
        if (stays) StayingSheet { stays = false }
    }
}

/** The cards below the answer: what was only said, what was left out, what stays behind, what the phone goes away for, and what's safe. */
@Composable
private fun Rest(a: Answer, context: Context, detail: (Check) -> Unit, open: (String) -> Unit, stays: () -> Unit) {
    if (a.said.isNotEmpty()) SectionCard(tr("You said so")) { Lines(a.said, detail) }
    if (a.skipped.isNotEmpty()) SectionCard(tr("Skipped")) { a.skipped.forEachIndexed { i, c ->
        if (i > 0) GlassDivider()
        WordsAndButton(150.sp, QeftoSpace.s, { ThingRow(c.id.title, { Sign(c.id) }, { Marked(c.mark, c.words) }) }) {
            GlassButton(tr("Look again"), { SwitchBook.update(context) { s -> s.copy(out = s.out - c.id.pieces.toSet(), checked = s.checked.copy(skipped = s.checked.skipped - c.id.key)) } }, Modifier.semantics { contentDescription = tr("Look again: {}", c.id.title) }, kind = ButtonKind.Chip)
        }
    } }
    if (a.cannot.isNotEmpty()) SectionCard(tr("Not possible yet")) { a.cannot.forEachIndexed { i, c ->
        if (i > 0) GlassDivider()
        ThingRow(c.id.title, { Sign(c.id) }, { Marked(c.mark, tr("Android keeps them from Qefto")) }, { detail(c) })
    } }
    StayingCard(stays)
    // All four with their icons, or none: where one doesn't fit, a mixture looks like a fault.
    val tight = tightScreen()
    SectionCard(tr("What's next?")) {
        Next.entries.chunked(2).forEach { two -> ButtonRow { two.forEach { n -> GlassButton(n.title, { open(Inner.NEXT + n.key) }, Modifier.weight(1f), icon = n.icon.takeUnless { tight }) } } }
    }
    if (a.safe.isNotEmpty()) {
        var all by rememberSaveable { mutableStateOf(false) }
        GlassPanel { Unfold(all, above = {
            Row(Modifier.fillMaxWidth().qeftoClickable(label = tr("{} checks are safe", a.safe.size), shape = RoundedCornerShape(QeftoRadius.chip)) { all = !all }.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                QeftoText(if (a.safe.size == 1) tr("1 check is safe") else tr("{} checks are safe", a.safe.size), Modifier.weight(1f), style = Qefto.type.headline)
                val turned by animateFloatAsState(if (all) -90f else 90f, if (rememberReducedMotion()) snap() else tween(220), label = "Chevron")
                QeftoIcon(R.drawable.ic_chevron, null, Modifier.graphicsLayer { rotationZ = turned }, size = 18.dp, tint = QeftoColors.Muted)
            }
        }) { Lines(a.safe, null) } }
    }
}

/** A check's own sign; WhatsApp is known by its icon. */
@Composable
private fun Sign(id: CheckId) {
    val context = LocalContext.current
    if (id != CheckId.WhatsApp) { Well(id.icon); return }
    // Looked up while the light is still walking, so it's there with its row; nothing else stands in for it meanwhile (N-455).
    val known by produceState(CheckRun.whatsApp) { CheckRun.meetWhatsApp(context); value = CheckRun.whatsApp ?: (null to null) }
    val picture = known?.second
    if (known != null && picture == null) Well(id.icon)
    else Box(Modifier.size(40.dp)) { if (picture != null) dev.nostafobic.qefto.design.FadeInImage(picture, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
}

@Composable
private fun Lines(list: List<Check>, detail: ((Check) -> Unit)?) = list.forEachIndexed { i, c ->
    if (i > 0) GlassDivider()
    ThingRow(c.id.title, { Sign(c.id) }, { Marked(c.mark, c.words) }, detail?.let { d -> { d(c) } })
}

// ---- The pop-ups of checks that aren't a tile ------------------------------------------------------------------------------------

/** One check's pop-up: what it's about, how to settle it, and leaving it out. */
@Composable
internal fun CheckSheet(check: Check, book: SwitchState, looked: Looked, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun said(vararg keys: String) { val now = System.currentTimeMillis(); SwitchBook.update(context) { s -> s.copy(checked = s.checked.copy(said = s.checked.said + keys.associateWith { now }, skipped = s.checked.skipped - check.id.key)) }; close() }
    val skip: @Composable () -> Unit = {
        if (check.mark == Mark.Not) GlassButton(tr("Skip"), { SwitchBook.update(context) { s -> s.copy(checked = s.checked.copy(skipped = s.checked.skipped + check.id.key)) }; close() }, kind = ButtonKind.Quiet)
    }
    when (check.id) {
        CheckId.Way -> PassSheet(looked, book, skip, close)
        CheckId.Telegram -> {
            val r = looked.telegram.orEmpty().let { all -> all.firstOrNull { it.says?.others == 0 } ?: all.firstOrNull { it.says?.let { s -> s.password && !s.email || s.days in 1..31 } == true } ?: all.firstOrNull() }?.says
            GlassDialog(close, tr("Telegram"), actions = {
                GlassButton(tr("Look again"), { close(); scope.launch { CheckRun.again(context, CheckId.Telegram) } }, kind = ButtonKind.Primary); skip()
            }) {
                Marked(check.mark, check.words)
                QeftoText(tr("On a new phone Telegram sends a code to your other devices first. With none, it has to reach your number."), style = Qefto.type.body)
                if (r != null) {
                    if (r.others == 0) Note(tr("Sign in once on a computer, a tablet or another phone: Telegram › Settings › Devices › Link Desktop Device."))
                    GlassDivider(); Fact(tr("Other devices, used in the last 60 days"), count(r.others))
                    GlassDivider(); Fact(tr("Two-step password"), if (r.password) tr("On") else tr("Off"))
                    if (r.password) { GlassDivider(); Fact(tr("Recovery email"), if (r.email) tr("On") else tr("Missing")) }
                    if (r.password && !r.email) Note(tr("Add one in Telegram › Settings › Privacy and Security › Two-Step Verification. Without it, a forgotten password locks you out."))
                    if (r.days > 0) { GlassDivider(); Fact(tr("An unused account is deleted after"), tr("{} days", r.days)) }
                }
            }
        }
        CheckId.WhatsApp -> GlassDialog(close, "WhatsApp", actions = {
            GlassButton(tr("It has its own backup"), { said("whatsapp") }, kind = ButtonKind.Primary); skip()
        }) {
            Marked(check.mark, check.words)
            QeftoText(tr("WhatsApp writes its chats into a file of its own. Qefto keeps that file with its folder, and WhatsApp on the new phone can open it."), style = Qefto.type.body)
            Steps(tr("In WhatsApp, open Settings › Chats › Chat backup"), tr("Tap Back up, then come back here"))
            Note(tr("Does it back up to Google? Then the chats are there, and Qefto takes your word for it."))
        }
        CheckId.Codes -> GlassDialog(close, if (looked.codes.size == 1) looked.codes[0].name else check.id.title, actions = {
            GlassButton(tr("I've done it"), { said(*looked.codes.map { "codes:${it.pkg}" }.toTypedArray()) }, kind = ButtonKind.Primary); skip()
        }) {
            QeftoText(tr("Its codes are locked to this phone. Move them yourself:"), style = Qefto.type.body)
            looked.codes.forEach { app ->
                if (looked.codes.size > 1) QeftoText(app.name, style = Qefto.type.headline)
                if (app.pkg == CheckRun.GOOGLE_CODES) Steps(tr("Open it, then its menu › Transfer accounts › Export accounts"), tr("Scan the code it shows with the other phone"))
                else Steps(tr("Open it and look in its settings for Export, Transfer or Backup"), tr("Keep what it gives you somewhere else than on this phone"))
            }
            Note(tr("Only this phone? Save each account's own backup codes first."))
        }
        CheckId.Google -> GlassDialog(close, tr("Google's own backup"), actions = {
            GlassButton(tr("It's on"), { said("google") }, kind = ButtonKind.Primary)
            GlassButton(tr("Open its settings"), { openBackup(context) }); skip()
        }) { QeftoText(tr("It brings back some apps' data that Qefto can't reach without root, but only the latest copy. Qefto can't see whether it's on."), style = Qefto.type.body) }
        CheckId.Proof -> GlassDialog(close, tr("Does it really come back?"), actions = { GlassButton(tr("Try again"), { close(); scope.launch { CheckRun.again(context, CheckId.Proof) } }, kind = ButtonKind.Primary) }) {
            Marked(check.mark, check.words)
            looked.proof?.damaged.orEmpty().forEach { ThingRow(it, { Well(R.drawable.ic_file) }) }
            QeftoText(tr("The one on this phone is fine. Delete it in Cloud, and the next backup sends it again."), style = Qefto.type.body)
            Note(tr("Three files are picked anew each time. If this happens again, don't erase the phone."))
        }
        else -> Unit
    }
}

@Composable
private fun Fact(name: String, value: String) = Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
    QeftoText(name, Modifier.weight(1f), style = Qefto.type.callout); QeftoText(value, style = Qefto.type.label)
}

@Composable
internal fun Steps(vararg steps: String) = Column(verticalArrangement = Arrangement.spacedBy(QeftoSpace.s)) {
    steps.forEachIndexed { i, s -> Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(QeftoSpace.s)) { QeftoText("${dev.nostafobic.qefto.design.num((i + 1).toString())}.", style = Qefto.type.label, color = QeftoColors.Muted); QeftoText(s, Modifier.weight(1f), style = Qefto.type.body) } }
}

/** Android's own page for Google's backup, or the closest one this phone has. */
private fun openBackup(context: Context) {
    val ways = listOf(Intent().setClassName("com.google.android.gms", "com.google.android.gms.backup.component.BackupSettingsActivity"), Intent(Settings.ACTION_PRIVACY_SETTINGS), Intent(Settings.ACTION_SETTINGS))
    for (way in ways) if (runCatching { context.startActivity(way.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
}

/** Typing the passphrase once, to see that it's still known: a try, which opens and locks nothing. One account after the other. */
@Composable
private fun PassSheet(looked: Looked, book: SwitchState, skip: @Composable () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val now = System.currentTimeMillis()
    val all = looked.holders
    val one = all.firstOrNull { h -> (book.checked.typed[h.key] ?: 0L) <= 0L && !Checkup.saying(book.checked, "paper:${h.key}", now) } ?: all.firstOrNull()
    var word by remember(one) { mutableStateOf("") }
    var wrong by remember(one) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun done(change: (Told) -> Told, words: String) {
        val next = SwitchBook.update(context) { s -> s.copy(checked = change(s.checked).let { it.copy(skipped = it.skipped - CheckId.Way.key) }) }.checked
        if (all.all { (next.typed[it.key] ?: 0L) > 0L || Checkup.saying(next, "paper:${it.key}", now) }) { close(); toast.show(words) }
    }
    GlassDialog(close, if (all.size > 1) tr("Test your passphrases") else tr("Test your passphrase"), actions = {
        GlassButton(if (busy) tr("Testing") else tr("Test it"), {
            val typed = word.toCharArray(); val h = one ?: return@GlassButton
            busy = true
            scope.launch {
                val right = Cloud.of(context, h.account).opensWith(typed)
                busy = false; word = ""
                if (right == null) toast.show(tr("Telegram didn't answer. Is the phone online?"), error = true)
                else if (right) done({ it.copy(typed = it.typed + (h.key to System.currentTimeMillis())) }, tr("That's it. You can get in without this phone.")) else wrong = true
            }
        }, kind = ButtonKind.Primary, enabled = word.isNotEmpty() && !busy && one != null)
        GlassButton(tr("I have the recovery key on paper"), { one?.let { h -> done({ it.copy(said = it.said + ("paper:${h.key}" to System.currentTimeMillis())) }, tr("Good. Keep it somewhere other than this phone.")) } })
        skip()
    }) {
        QeftoText(if (all.size > 1 && one != null) tr("If this phone is gone, they're the only way in. Type the one for {}.", one.name) else tr("If this phone is gone, it's the only way in. Type the one that opens your cloud."), style = Qefto.type.body)
        NoteUnder(if (wrong) tr("That isn't it. Nothing is locked; try again.") else "") {
            GlassField(word, { word = it; wrong = false }, Modifier.fillMaxWidth(), label = tr("Cloud passphrase"), visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
        }
    }
}

// ---- What stays behind -------------------------------------------------------------------------------------------------------------

@Composable
private fun StayingCard(open: () -> Unit) {
    val context = LocalContext.current
    val apps by produceState<List<InstalledApp>?>(null) { value = CheckRun.staying(context) }
    val n = apps?.size ?: return
    if (n == 0) return
    SectionCard(tr("Can't be backed up without root")) {
        Row(Modifier.fillMaxWidth().qeftoClickable(label = tr("What stays behind"), shape = RoundedCornerShape(QeftoRadius.chip), onClick = open).heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy((-14).dp)) { apps.orEmpty().sortedBy { first(it.pkg) == null }.take(3).forEach { AppPicture(it, 32.dp) } }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
                QeftoText(if (n == 1) tr("Logins and chats in 1 app") else tr("Logins and chats in {} apps", n), style = Qefto.type.headline)
                Marked(Mark.Blind, tr("You'll sign in again"))
            }
            QeftoIcon(R.drawable.ic_chevron, null, size = 18.dp, tint = QeftoColors.Muted)
        }
    }
}

@Composable
internal fun AppPicture(app: InstalledApp, size: Dp = 40.dp) {
    val context = LocalContext.current
    val icon by produceState<Bitmap?>(null, app.pkg) { value = AppBackup.icon(context, app) }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        val picture = icon
        if (picture != null) dev.nostafobic.qefto.design.FadeInImage(picture, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) else QeftoIcon(R.drawable.ic_apps, null, size = size / 2, tint = QeftoColors.Muted)
    }
}

/** What to do before the phone goes, for apps where signing in again isn't enough. */
private fun first(pkg: String): String? = when (pkg) {
    in CheckRun.WHATSAPP -> tr("Has its own chat backup: keep its folder on")
    CheckRun.SIGNAL -> tr("Turn on Signal's own backup first")
    in CheckRun.CODES -> tr("Export its codes first")
    else -> null
}

private const val AGAIN_SHOWN = 4

@Composable
internal fun StayingSheet(close: () -> Unit) {
    val context = LocalContext.current
    val apps by produceState<List<InstalledApp>>(emptyList()) { value = CheckRun.staying(context) }
    var all by rememberSaveable { mutableStateOf(false) }
    GlassDialog(close, tr("What stays behind")) {
        QeftoText(tr("Android keeps every app's own data to itself. The apps come back; you sign in again."), style = Qefto.type.body)
        val (now, again) = apps.partition { first(it.pkg) != null }
        if (now.isNotEmpty()) {
            QeftoText(tr("Do something first"), Modifier.semantics { heading() }, style = Qefto.type.headline)
            now.forEach { ThingRow(it.label, { AppPicture(it) }, { Note(first(it.pkg).orEmpty()) }) }
        }
        if (again.isNotEmpty()) {
            QeftoText("${tr("Only sign in again")} · ${count(again.size)}", Modifier.semantics { heading() }, style = Qefto.type.headline)
            (if (all) again else again.take(AGAIN_SHOWN)).forEach { ThingRow(it.label, { AppPicture(it) }) }
            if (!all && again.size > AGAIN_SHOWN) GlassButton(tr("Show the other {}", again.size - AGAIN_SHOWN), { all = true }, Modifier.fillMaxWidth())
        }
    }
}
