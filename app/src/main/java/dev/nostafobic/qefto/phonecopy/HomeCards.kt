package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.text.format.Formatter
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.Jobs
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.RunningNotices
import dev.nostafobic.qefto.cloud.BackupHolds
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.CloudTransfer
import dev.nostafobic.qefto.cloud.TelegramLimits
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.GlassProgress
import dev.nostafobic.qefto.design.Note
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoRadius
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.TransferMeter
import dev.nostafobic.qefto.design.ViewSwitch
import dev.nostafobic.qefto.design.dayText
import dev.nostafobic.qefto.design.num
import dev.nostafobic.qefto.design.qeftoClickable
import dev.nostafobic.qefto.design.tightScreen
import dev.nostafobic.qefto.design.timeText
import dev.nostafobic.qefto.design.told
import dev.nostafobic.qefto.design.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import java.io.File

/*
 * 3.0.0-rc2 (N-457): what Switch's Home says below the phone: what it copies now or when it does so next, what takes the room
 * in the cloud, and the two ways to more: an emergency file, and a new phone.
 */

// ---- Now, or next ------------------------------------------------------------------------------------------------------------

/** What's being copied: [what] it is, [done] of [of] things, and [sent] of [bytes] where they're known; without bytes [done] is the one it's at. An empty [what]: it's still looking. */
@Immutable
internal data class Copying(@param:DrawableRes val icon: Int, val what: String, val done: Int = 0, val of: Int = 0, val sent: Long = 0L, val bytes: Long = 0L)

/** What the shared check does now ([CameraBackup.run]); null while it rests. It says what the circle at the top and Transfers say. */
internal fun copying(context: Context): Flow<Copying?> = combine(Jobs.backup(context), CameraBackup.status, PhoneCopy.current) { (rows, pass), status, kind ->
    when {
        kind != null -> Copying(kind.kind.icon, kind.kind.title, kind.index + 1, kind.count)
        pass != null && pass.count > 0 -> {
            val row = rows.firstOrNull { it.second.backup && it.second.state == CloudTransfer.State.Running }?.second
            val job = row?.batch?.let(BackupHolds::jobOf)
            val sent = (pass.before + (row?.done ?: 0L).coerceIn(0, pass.size)).coerceAtMost(pass.bytes)
            Copying(when (job) { BackupHolds.APPS -> R.drawable.ic_apps; BackupHolds.CAMERA -> R.drawable.ic_photo; null -> R.drawable.ic_backup; else -> R.drawable.ic_folder },
                when (job) { BackupHolds.APPS -> tr("Apps"); BackupHolds.CAMERA -> tr("Camera"); null -> pass.name; else -> File(job).name }, pass.index.coerceAtMost(pass.count), pass.count, sent, pass.bytes)
        }
        status.running -> Copying(R.drawable.ic_backup, "")
        else -> null
    }
}

/** When the next copy comes, worked out without Android. */
internal object NextCopy {
    /** What a check has to wait for now. */
    enum class Needs { Wifi, Charger, Battery }

    /** From when on there's something to copy; [now] where there is already, 0 where nothing is turned on. */
    fun from(book: SwitchState, known: Known, can: Set<CopyKind>, now: Long): Long {
        val kinds = book.on.filter { it in can }
        val files = known.folders.filter { it.on }
        if (kinds.isEmpty() && files.isEmpty()) return 0L
        if (known.facts.waiting > known.outside || files.any { it.others > 0 } || CopyKind.Apps in kinds && book.filesLeft > 0) return now
        // With folders alone it's whenever something new is there.
        return kinds.minOfOrNull { k -> (book.kinds[k]?.at ?: 0L).let { last -> if (last <= 0L) now else PhoneCopy.next(k, book.every, last) } }?.coerceAtLeast(now) ?: 0L
    }

    /** A title and a line: when, and what it takes. */
    fun say(from: Long, needs: Needs?, wifi: Boolean, charging: Boolean, now: Long): Pair<String, String> {
        val rule = when { wifi && charging -> tr("On Wi-Fi, while it's charging"); wifi -> tr("Only on Wi-Fi"); charging -> tr("While it's charging"); else -> tr("Also on mobile data") }
        fun day(t: Long) = (t + java.util.TimeZone.getDefault().getOffset(t)).floorDiv(86_400_000L)
        return when {
            from <= 0L -> tr("The next copy comes with the next new file") to rule
            from <= now && needs != null -> when (needs) { Needs.Wifi -> tr("Waiting for Wi-Fi"); Needs.Charger -> tr("Waiting for the charger"); Needs.Battery -> tr("Waiting for a fuller battery") } to tr("The next copy starts by itself then.")
            // A check runs about once an hour; Android decides the minute.
            from <= now -> tr("Next copy within the hour") to rule
            day(from) == day(now) -> tr("Next copy around {}", timeText(from)) to rule
            else -> tr("Next copy tomorrow, around {}", timeText(from)) to rule
        }
    }

    /** What's missing now for a check to run, as [CameraBackup] asks it of Android. */
    fun needs(context: Context, settings: CameraBackup.Settings): Needs? {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return when {
            settings.wifiOnly && !PhoneFacts.unmetered(context) || !PhoneFacts.online(context) -> Needs.Wifi
            settings.charging && battery != null && battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0 -> Needs.Charger
            battery?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) == true -> Needs.Battery
            else -> null
        }
    }
}

/** What it's doing now and how far that is, or when the next copy comes. A tap opens Transfers. */
@Composable
internal fun NowCard(known: Known, book: SwitchState, going: Copying?, open: () -> Unit) {
    GlassPanel(Modifier.qeftoClickable(label = tr("Transfers"), shape = RoundedCornerShape(QeftoRadius.card), onClick = open)) {
        ViewSwitch(going, label = "Now", key = { it != null }) { if (it != null) Now(it) else Coming(known, book) }
    }
}

@Composable
private fun Now(going: Copying) {
    val meter = remember { TransferMeter() }
    var left by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(going.sent, going.bytes) {
        if (going.bytes <= 0) { left = null; return@LaunchedEffect }
        meter.add(android.os.SystemClock.elapsedRealtime(), going.sent)
        left = meter.rate?.takeIf { it > 0f }?.let { TransferMeter.timeLeft(((going.bytes - going.sent) / it).toLong()) }
    }
    // Telegram says it once; whether it still holds is asked every few seconds.
    val slow by produceState(TelegramLimits.holds(upload = true)) { while (true) { value = TelegramLimits.holds(upload = true); delay(2_000) } }
    val part = if (going.bytes > 0) (going.sent.toFloat() / going.bytes).coerceIn(0f, 1f) else null
    Column(verticalArrangement = Arrangement.spacedBy(QeftoSpace.m)) {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
            Well(going.icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
                QeftoText(if (going.what.isEmpty()) tr("Looking for new files") else tr("Copying now: {}", going.what), style = Qefto.type.headline, maxLines = 2)
                // While Telegram holds it back a time would only be a guess.
                if (going.of > 0) Note(listOfNotNull(tr("{} of {}", count(going.done), count(going.of)), left.takeUnless { slow }).joinToString(" · "))
            }
            if (part != null) QeftoText(num("${(part * 100).toInt()}%"), style = Qefto.type.title)
        }
        if (going.of > 1 || going.what.isEmpty() || part != null) GlassProgress(part ?: if (going.of > 0) (going.done - 1f).coerceAtLeast(0f) / going.of else null, Modifier.clearAndSetSemantics {})
        if (slow) Note(told(RunningNotices.LIMITED))
    }
}

@Composable
private fun Coming(known: Known, book: SwitchState) {
    val context = LocalContext.current
    // Wi-Fi and the charger come and go while the page is there.
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(15_000); value = System.currentTimeMillis() } }
    val settings = CameraBackup.settings(context)
    val (title, rule) = remember(known, book, settings, now) { NextCopy.say(NextCopy.from(book, known, PhoneCopy.sources.mapTo(HashSet()) { it.kind }, now), NextCopy.needs(context, settings), settings.wifiOnly, settings.charging, now) }
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
        Well(R.drawable.ic_history)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) { QeftoText(title, style = Qefto.type.headline); Note(rule) }
    }
}

/** What's going now, looked at twice a second at most: a fast transfer tells of every piece. */
@Composable
internal fun rememberCopying(): Copying? {
    val context = LocalContext.current
    // It knows at once whether anything goes, so the page opens with the right card.
    val now by produceState(if (CameraBackup.status.value.running || PhoneCopy.current.value != null) Copying(R.drawable.ic_backup, "") else null) { copying(context).conflate().collect { value = it; delay(500) } }
    return now
}

// ---- What takes the room -----------------------------------------------------------------------------------------------------

/** How much is kept in the cloud, and of what: the largest in the theme's colour, the rest in quieter and quieter steps of the words'. */
@Composable
internal fun KeptCard(kept: Map<Kept, Long>) {
    val context = LocalContext.current
    val all = kept.entries.filter { it.value > 0 }.sortedByDescending { it.value }.map { it.key to it.value }
    if (all.isEmpty()) return
    fun size(bytes: Long) = num(Formatter.formatShortFileSize(context, bytes))
    val p = Qefto.palette
    val colours = all.indices.map { i -> if (i == 0) p.accent else lerp(p.surface, p.ink, STEPS[i.coerceAtMost(STEPS.size) - 1]) }
    val sum = all.sumOf { it.second }
    GlassPanel(Modifier.clearAndSetSemantics { contentDescription = tr("{} kept in your Telegram", size(sum)) + ". " + all.joinToString(", ") { "${it.first.title} ${size(it.second)}" } }) {
        val line = tr("{} kept in your Telegram", "\n").split("\n")
        Row(horizontalArrangement = Arrangement.spacedBy(QeftoSpace.s)) {
            // The number stands out, and the words around it keep the language's own order.
            line[0].trim().takeIf { it.isNotEmpty() }?.let { QeftoText(it, Modifier.alignByBaseline(), style = Qefto.type.body) }
            QeftoText(size(sum), Modifier.alignByBaseline(), style = Qefto.type.title, maxLines = 1)
            line.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { QeftoText(it, Modifier.weight(1f).alignByBaseline(), style = Qefto.type.body) }
        }
        Row(Modifier.fillMaxWidth().height(12.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            all.forEachIndexed { i, (_, bytes) ->
                val first = if (i == 0) 6.dp else 2.dp; val last = if (i == all.lastIndex) 6.dp else 2.dp
                // Never too thin to be seen, however little it is.
                Box(Modifier.weight((bytes.toFloat() / sum).coerceAtLeast(0.02f)).fillMaxHeight().background(colours[i], RoundedCornerShape(topStart = first, bottomStart = first, topEnd = last, bottomEnd = last)))
            }
        }
        val two = !tightScreen()
        Column(verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
            all.indices.chunked(if (two) 2 else 1).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(QeftoSpace.l)) {
                    row.forEach { i -> Legend(colours[i], all[i].first.title, size(all[i].second), Modifier.weight(1f)) }
                    if (two && row.size == 1) Box(Modifier.weight(1f))
                }
            }
        }
    }
}
private val STEPS = floatArrayOf(0.62f, 0.42f, 0.26f)

@Composable
private fun Legend(colour: Color, name: String, size: String, modifier: Modifier) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(QeftoSpace.s), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(8.dp).clip(RoundedCornerShape(3.dp)).background(colour))
    QeftoText(name, Modifier.weight(1f), style = Qefto.type.callout, maxLines = 1)
    QeftoText(size, style = Qefto.type.callout.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), maxLines = 1)
}

// ---- Two ways on ----------------------------------------------------------------------------------------------------------------

/** The emergency file and the way to a new phone, side by side; one under the other where the words need the room. */
@Composable
internal fun Ways(open: (String) -> Unit) {
    val context = LocalContext.current
    val state by remember { EmergencyBook.state(context) }.collectAsState()
    val last = state.last
    val file: @Composable () -> Unit = { if (state.making != null) Note(tr("Being made now")) else if (last != null) Marked(if (last.safe) Mark.Safe else Mark.Not, dayText(last.at)) else Note(tr("None yet")) }
    val phone: @Composable () -> Unit = { Note(tr("Move there, step by step")) }
    val emergency = { open(Inner.EMERGENCY) }
    val move = { open(Inner.NEXT + Next.New.key + Inner.HOME) }
    if (tightScreen()) {
        GlassPanel { ThingRow(tr("Emergency file"), { Well(R.drawable.ic_usb) }, file, emergency) }
        GlassPanel { ThingRow(tr("New phone"), { Well(R.drawable.ic_phone) }, phone, move) }
    } else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m)) {
        Way(R.drawable.ic_usb, tr("Emergency file"), emergency, Modifier.weight(1f), file)
        Way(R.drawable.ic_phone, tr("New phone"), move, Modifier.weight(1f), phone)
    }
}

@Composable
private fun Way(@DrawableRes icon: Int, title: String, open: () -> Unit, modifier: Modifier, under: @Composable () -> Unit) {
    GlassPanel(modifier.fillMaxHeight().qeftoClickable(label = title, shape = RoundedCornerShape(QeftoRadius.card), onClick = open)) {
        Well(icon)
        Column(Modifier.heightIn(min = 40.dp), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) { QeftoText(title, style = Qefto.type.headline); under() }
    }
}
