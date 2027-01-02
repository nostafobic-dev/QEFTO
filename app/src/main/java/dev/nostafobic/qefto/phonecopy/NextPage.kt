package dev.nostafobic.qefto.phonecopy

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.numberEnding
import dev.nostafobic.qefto.design.ButtonKind
import dev.nostafobic.qefto.design.ButtonRow
import dev.nostafobic.qefto.design.GlassButton
import dev.nostafobic.qefto.design.GlassDialog
import dev.nostafobic.qefto.design.GlassDivider
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.Note
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoRadius
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.SectionCard
import dev.nostafobic.qefto.design.TickRow
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.num
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.QeftoPage
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/** Something to know; it has nothing to tick. */
internal class Hint(@param:DrawableRes val icon: Int, val title: String, val says: String)

/** What a step is: one Qefto sees for itself, or one the person says is done. */
internal sealed interface Tick {
    /** Nothing in the checkup is open. */
    data object Settled : Tick
    /** A copy made since this page is open, or just before. */
    data object LastCopy : Tick
    /** The get-back page is somewhere else. */
    data object Page : Tick
    data class Own(val title: String, val says: String, @param:DrawableRes val icon: Int) : Tick
}

/**
 * What the phone goes away for (docs/v3/03-checkup.md › What's next): what has to be done first has a box, advice has none, and
 * the button waits for every box. Qefto never erases anything itself: it opens Android's page.
 */
internal enum class Next(val key: String, private val called: String, @param:DrawableRes val icon: Int, val ticks: List<Tick>, private val button: String) {
    Reset("reset", msg("Factory reset"), R.drawable.ic_reset, listOf(Tick.Settled, Tick.LastCopy, Tick.Page), msg("Open Android's settings")),
    Repair("repair", msg("Technician"), R.drawable.ic_settings, listOf(Tick.LastCopy, Tick.Own(msg("The SIM and the card are out"), msg("They aren't needed for a repair."), R.drawable.ic_sim)), msg("Open Android's settings")),
    New("new", msg("New phone"), R.drawable.ic_phone, listOf(Tick.Settled, Tick.LastCopy, Tick.Own(msg("WhatsApp and the authenticator are moved"), msg("Each has its own transfer, and it needs both phones."), R.drawable.ic_swap)), msg("I'm ready")),
    Lost("lost", msg("Just in case"), R.drawable.ic_shield, listOf(Tick.Own(msg("Find My Device is on"), msg("Look once, while you still have the phone."), R.drawable.ic_search), Tick.Own(msg("The SIM has a PIN"), msg("Or someone can put it in another phone and get your codes."), R.drawable.ic_sim),
        Tick.Own(msg("Message texts are hidden on the lock screen"), msg("So nobody reads a code without unlocking it."), R.drawable.ic_chat), Tick.Page), msg("Done"));

    val title: String get() = tr(called)
    val act: String get() = tr(button)

    fun hints(samsung: Boolean): List<Hint> = when (this) {
        Reset -> listOf(Hint(R.drawable.ic_search, tr("Search Android's settings for “erase”"), tr("Every maker puts the reset somewhere else. Qefto never erases anything itself.")),
            Hint(R.drawable.ic_person, tr("If you give the phone away"), tr("Remove your Google account first, or the next person can't use it.")),
            Hint(R.drawable.ic_reset, tr("When it starts again, let Google's backup come first"), tr("Then install Qefto. It adds what's missing.")))
        Repair -> listOf(Hint(R.drawable.ic_search, if (samsung) tr("Search the settings for “Maintenance mode”") else tr("Search the settings for “Repair mode”"), if (samsung) tr("It hides your photos, chats and accounts. You turn it off with your own PIN when the phone is back.") else tr("Not every phone has it. It hides your photos, chats and accounts until you turn it off with your own PIN.")),
            Hint(R.drawable.ic_key, tr("Don't give your PIN"), tr("With that mode on, nobody needs it.")))
        New -> listOf(Hint(R.drawable.ic_phone, tr("Keep this phone until the new one is checked"), ""),
            Hint(R.drawable.ic_reset, tr("On the new phone, let Google's backup come first"), tr("Then install Qefto. It adds what's missing.")))
        Lost -> listOf(Hint(R.drawable.ic_eye, tr("Qefto goes on looking"), tr("It looks every day by itself, and tells you when something stops being safe.")))
    }

    companion object { fun of(key: String): Next? = entries.firstOrNull { it.key == key } }
}

/** Since when everything that's on is in the copy: the oldest of the kinds' last copies, and the last check. */
internal fun lastCopy(book: SwitchState, can: List<CopyKind>): Long = (book.on.filter { it in can }.map { book.kinds[it]?.at ?: 0L } + book.lastRun).min()

@Composable
internal fun NextPage(next: Next, known: Known?, book: SwitchState, emergency: () -> Unit = {}, /** To the checkup, where what's open is settled. */ check: () -> Unit = {}, back: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val looked by CheckRun.last.collectAsState()
    val status by CameraBackup.status.collectAsState()
    val copying by PhoneCopy.current.collectAsState()
    // Kept while the page is: each time the phone goes away is a new one.
    var own by rememberSaveable(next) { mutableStateOf(setOf<Int>().joinToString(",")) }
    val ticked = own.split(',').mapNotNull { it.toIntOrNull() }.toSet()
    var page by rememberSaveable { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf(false) }
    val now = known?.facts?.now ?: System.currentTimeMillis()
    val answer = remember(known, book, looked) { val l = looked; if (l == null || known == null) null else Checkup.answer(CheckRun.checks(context, known, l, maxOf(l.at, now), book)) }
    // Every kind has to be in it: a check that found nothing due copies nothing. And no photo may still be on its way.
    val made = lastCopy(book, PhoneCopy.sources.map { it.kind })
    val onItsWay = known?.let { (it.facts.waiting - it.outside).coerceAtLeast(0) } ?: 0
    val fresh = made > 0 && now - made < TimeUnit.MINUTES.toMillis(30) && onItsWay == 0 && !status.running && copying == null
    val states = next.ticks.mapIndexed { i, t -> when (t) { Tick.Settled -> answer?.open?.isEmpty() == true; Tick.LastCopy -> fresh; Tick.Page -> page; is Tick.Own -> i in ticked } }
    val left = states.count { !it }
    QeftoPage {
        LargeTitle(next.title, onBack = back)
        SectionCard(tr("Before you go on"), spacing = QeftoSpace.xs) {
            next.ticks.forEachIndexed { i, t ->
                val on = if (states[i]) ToggleableState.On else ToggleableState.Off
                when (t) {
                    Tick.Settled -> Step(tr("Nothing is left open"), answer?.let { if (it.open.isNotEmpty()) it.big else if (it.skipped.isNotEmpty()) tr("{} skipped", it.skipped.size) else tr("The checkup is settled") } ?: tr("Run the checkup first"), on, R.drawable.ic_check) { check() }
                    Tick.LastCopy -> Step(tr("One last copy"), when { status.running || copying != null -> tr("Copying what's new"); fresh -> tr("Made {}", whenText(made, now)); onItsWay > 0 -> tr("{} photos are still on their way", count(onItsWay)); else -> tr("So today's photos are in it too") }, on, R.drawable.ic_backup) { if (!status.running && copying == null) copyNow(context, toast) }
                    Tick.Page -> Step(tr("The get-back page is somewhere else"), if (page) tr("Sent or printed") else tr("With someone you trust, or on paper"), on, R.drawable.ic_doc) { sheet = true }
                    is Tick.Own -> Step(tr(t.title), tr(t.says), on, t.icon) { own = (if (i in ticked) ticked - i else ticked + i).joinToString(",") }
                }
            }
        }
        GlassButton(next.act, {
            when (next) {
                Next.Reset, Next.Repair -> try { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) { toast.show(tr("Open Android's settings yourself."), error = true) }
                Next.New -> { toast.show(tr("Install Qefto on the new phone, sign in, and open Switch › Restore.")); back() }
                Next.Lost -> { toast.show(tr("Qefto looks every day by itself from now on.")); back() }
            }
        }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, enabled = left == 0)
        if (left > 0) QeftoText(if (left == 1) tr("1 more to tick") else tr("{} more to tick", left), Modifier.fillMaxWidth(), style = Qefto.type.callout, color = QeftoColors.Muted, textAlign = TextAlign.Center)
        // For a new system too: the one thing here that doesn't need Telegram.
        if (next == Next.Reset) GlassPanel { EmergencyRow(emergency) }
        SectionCard(tr("Good to know")) { next.hints(Build.MANUFACTURER.equals("samsung", ignoreCase = true)).forEachIndexed { i, h ->
            if (i > 0) GlassDivider()
            ThingRow(h.title, { Well(h.icon) }, if (h.says.isEmpty()) null else ({ Note(h.says) }))
        } }
    }
    if (sheet) GetBackSheet(looked?.holders.orEmpty(), book, { page = true; sheet = false }) { sheet = false }
}

@Composable
private fun Step(title: String, says: String, on: ToggleableState, @DrawableRes icon: Int, tap: () -> Unit) = TickRow(title, says, on, tap, lines = 3, quiet = true) { Well(icon) }

// ---- The get-back page ------------------------------------------------------------------------------------------------------------

/** One page on how to get this phone back, for someone you trust or on paper. No passphrase, key, code or whole number is on it. */
internal object GetBack {
    /** Where to get Qefto, as people type it. */
    private val HOME = dev.nostafobic.qefto.About.REPO.removePrefix("https://")

    /** [endings]: the last two digits of each account's number, or its name where Telegram didn't say. */
    fun steps(label: String, endings: List<String>): List<String> = listOf(tr("Get Qefto: {}", HOME),
        when {
            endings.isEmpty() -> tr("Sign in to Telegram with my number")
            endings.size == 1 -> if (endings[0].all(Char::isDigit)) tr("Sign in to Telegram with the number ending in {}", endings[0]) else tr("Sign in to Telegram as {}", endings[0])
            else -> tr("Sign in to Telegram with each of these: {}", endings.joinToString(", ") { if (it.all(Char::isDigit)) tr("the number ending in {}", it) else it })
        },
        if (endings.size > 1) tr("Type each account's passphrase, or its recovery key") else tr("Type the cloud passphrase, or the recovery key"),
        tr("Open Switch › Restore and choose {}", label))

    fun text(steps: List<String>): String = (listOf(tr("If my phone is gone"), "") + steps.mapIndexed { i, s -> "${num((i + 1).toString())}. $s" } + listOf("", tr("No passphrase, key or code is on this page."))).joinToString("\n")

    /** Draws the page on [canvas], [w] wide, with room around it. */
    fun draw(canvas: android.graphics.Canvas, w: Float, steps: List<String>) {
        val edge = w * 0.1f
        var y = edge
        fun put(text: String, size: Float, bold: Boolean, gap: Float) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK; textSize = size; typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL) }
            val lines = StaticLayout.Builder.obtain(text, 0, text.length, paint, (w - 2 * edge).toInt()).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.25f).build()
            canvas.save(); canvas.translate(edge, y); lines.draw(canvas); canvas.restore()
            y += lines.height + gap
        }
        put(tr("If my phone is gone"), w * 0.04f, true, w * 0.04f)
        steps.forEachIndexed { i, s -> put("${num((i + 1).toString())}. $s", w * 0.024f, false, w * 0.02f) }
        put(tr("No passphrase, key or code is on this page."), w * 0.018f, false, 0f)
    }

    fun print(context: Context, steps: List<String>): Boolean = runCatching {
        context.getSystemService(PrintManager::class.java).print("Qefto", Paper(steps), PrintAttributes.Builder().build())
    }.isSuccess

    private class Paper(private val steps: List<String>) : PrintDocumentAdapter() {
        private var size = PrintAttributes.MediaSize.ISO_A4
        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, stop: CancellationSignal?, done: LayoutResultCallback, extras: Bundle?) {
            if (stop?.isCanceled == true) { done.onLayoutCancelled(); return }
            val before = size
            size = new.mediaSize ?: PrintAttributes.MediaSize.ISO_A4
            done.onLayoutFinished(PrintDocumentInfo.Builder("qefto-get-back.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(1).build(), before != size || old == null)
        }
        override fun onWrite(pages: Array<out PageRange>?, to: ParcelFileDescriptor, stop: CancellationSignal?, done: WriteResultCallback) {
            val pdf = PdfDocument()
            try {
                // Points: a 72nd of an inch.
                val w = size.widthMils * 72 / 1000; val h = size.heightMils * 72 / 1000
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(w, h, 1).create())
                draw(page.canvas, w.toFloat(), steps)
                pdf.finishPage(page)
                FileOutputStream(to.fileDescriptor).use { pdf.writeTo(it) }
                done.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) { done.onWriteFailed(null) } finally { pdf.close() }
        }
    }
}

@Composable
internal fun GetBackSheet(holders: List<Holder>, book: SwitchState, done: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    var endings by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(holders) {
        val ids = holders.map { it.account to it.name }.ifEmpty { SwitchBook.account(context, book).let { id -> listOf(id to Cloud.of(context, id).profile.value?.name.orEmpty()) } }
        endings = ids.map { (id, name) -> Cloud.of(context, id).numberEnding().ifEmpty { name } }.filter { it.isNotBlank() }
    }
    var away by rememberSaveable { mutableStateOf(false) }
    val steps = GetBack.steps(book.label.ifEmpty { SwitchBook.phoneLabel() }, endings.orEmpty())
    GlassDialog(close, tr("The get-back page"), actions = {
        ButtonRow {
            GlassButton(tr("Send"), {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, GetBack.text(steps))
                if (runCatching { context.startActivity(Intent.createChooser(send, null)) }.isSuccess) away = true
            }, Modifier.weight(1f), icon = R.drawable.ic_share, kind = if (away) ButtonKind.Secondary else ButtonKind.Primary, enabled = endings != null)
            GlassButton(tr("Print"), { if (GetBack.print(context, steps)) away = true else toast.show(tr("This phone can't print."), error = true) }, Modifier.weight(1f), icon = R.drawable.ic_doc, enabled = endings != null)
        }
        // Qefto can't see whether it was really sent: the person says so.
        GlassButton(tr("It's somewhere else now"), done, Modifier.fillMaxWidth(), kind = if (away) ButtonKind.Primary else ButtonKind.Quiet)
    }) {
        val shape = RoundedCornerShape(QeftoRadius.tile)
        Column(Modifier.fillMaxWidth().background(QeftoColors.Well, shape).border(1.dp, Qefto.palette.ink.copy(alpha = 0.08f), shape).padding(QeftoSpace.l), verticalArrangement = Arrangement.spacedBy(QeftoSpace.m)) {
            QeftoText(tr("If my phone is gone"), style = Qefto.type.headline)
            Steps(*steps.toTypedArray())
            Note(tr("No passphrase, key or code is on this page."))
        }
    }
}
