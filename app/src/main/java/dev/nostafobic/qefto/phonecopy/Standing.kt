package dev.nostafobic.qefto.phonecopy

import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.design.num
import dev.nostafobic.qefto.design.tr
import java.util.concurrent.TimeUnit

/*
 * 3.0.0 (docs/v3/02-switch-home.md › Every state): what Switch says about this phone, worked out from plain facts without
 * Android, so every state can be tested. The rule above all: a thing counts as safe only when it's off this phone and has
 * arrived, and nothing old, left out or unseen is ever called safe.
 */

/** One kind of thing on this phone. [total] on the phone, [safe] of them in the cloud; [last]: when its copy was last up to date, 0 never. */
@Immutable
data class PieceFacts(val total: Int = 0, val safe: Int = 0, val on: Boolean = true, val last: Long = 0L)

/** What keeps the copies from going on, besides what the pieces say. */
enum class Hold { None, Wifi, Slow, Stopped, /** Someone paused it (N-456). */ Paused }

/** What's known of this phone now. */
@Immutable
data class Facts(
    val now: Long,
    /** Switch was set up on this phone. */
    val setUp: Boolean = true,
    /** The cloud is connected (signed in and open, or asleep and able to). */
    val telegram: Boolean = true,
    val pieces: Map<Piece, PieceFacts> = emptyMap(),
    /** Left out on purpose. */
    val out: Set<Piece> = emptySet(),
    /** When a check last finished, 0 never; why it didn't last night, in words to tell ([dev.nostafobic.qefto.design.told]), or null. */
    val lastRun: Long = 0L,
    val missed: String? = null,
    val hold: Hold = Hold.None,
    /** Photos waiting for Wi-Fi, and how many hours Telegram's limit still takes. */
    val waiting: Int = 0,
    val hours: Int = 0,
    /** All the copies' size, 0 when it isn't known. */
    val bytes: Long = 0L,
    /** A clean copy on its way: how far, 0 to 1, or null. */
    val redo: Float? = null,
    /** Single apps left out on purpose that nothing else brings back. */
    val apart: Int = 0,
    /** There's no internet now. */
    val offline: Boolean = false,
    /** What the checkup found open that isn't one of the pieces ([Checkup.home]). */
    val beyond: List<CheckId> = emptyList(),
    /** Not in the cloud, and said to be safe somewhere else. */
    val said: Set<Piece> = emptySet(),
    /** What Qefto can't copy on any phone yet (messages): it's named as that, and nobody is asked to settle it (N-455). */
    val cannot: Set<Piece> = emptySet(),
)

/** What can be done from Home now; the first one matters most. */
enum class HomeAct { SetUp, Connect, Check, Fix, Emergency, /** Back up now, or pause what goes. */ Run }

@Immutable
data class HomeSays(val big: String, val small: String, val pieces: Map<Piece, PieceSays>, val acts: List<HomeAct>, val open: List<Piece>, val closed: Boolean,
    /** What the number counts besides the pieces on the phone, or null. */ val also: String? = null)

internal object Standing {
    /** A copy older than this doesn't count as safe any more. */
    const val OLD_DAYS = 7L
    private fun days(ms: Long) = TimeUnit.MILLISECONDS.toDays(ms).toInt()

    /** Whether the copies have been standing still so long that nothing counts. */
    fun old(f: Facts): Boolean = f.lastRun > 0 && f.now - f.lastRun > TimeUnit.DAYS.toMillis(OLD_DAYS)

    /** How much of [piece] is safe, 0 to 1. Nothing to lose is safe too. */
    fun part(f: Facts, piece: Piece): Float {
        if (!f.setUp || !f.telegram || old(f)) return 0f
        val p = f.pieces[piece] ?: return 0f
        if (!p.on || p.last in 1 until f.now - TimeUnit.DAYS.toMillis(OLD_DAYS)) return 0f
        // Nothing of the kind on this phone: there's nothing to lose, once it has been looked at.
        if (p.total <= 0) return if (p.last > 0) 1f else 0f
        // Never quite full while one is missing, however many there are.
        return if (p.safe >= p.total) 1f else (p.safe.toFloat() / p.total).coerceIn(0f, 0.97f)
    }

    /** What isn't safe and wasn't left out on purpose, or said to be safe somewhere else. */
    fun open(f: Facts): List<Piece> = Piece.entries.filter { it !in f.out && it !in f.said && it !in f.cannot && part(f, it) < 1f }

    /** What was left out and isn't safe. */
    fun left(f: Facts): List<Piece> = Piece.entries.filter { it in f.out && it !in f.cannot && part(f, it) < 1f }

    /** "4 days old", "3 weeks old", "4 months old". */
    fun age(ms: Long): String = days(ms).coerceAtLeast(1).let { d ->
        when { d < 14 -> if (d == 1) tr("1 day old") else tr("{} days old", d); d < 60 -> tr("{} weeks old", d / 7); else -> tr("{} months old", d / 30) }
    }

    private fun verdict(f: Facts): String {
        val n = open(f).size + f.beyond.size
        return if (n == 1) tr("1 thing isn't safe yet") else if (n > 1) tr("{} things aren't safe yet", n)
            else if (left(f).isNotEmpty() || f.apart > 0 || f.said.isNotEmpty()) tr("Everything you chose is safe") else tr("Everything Qefto can check is safe")
    }

    /** [whenText]: when the last check was, in the phone's own words ("today, 03:12"); [size]: the copies' size, or null. */
    fun say(f: Facts, whenText: String, size: String? = null): HomeSays {
        val fresh = !f.setUp || !f.telegram
        val open = open(f)
        val left = left(f)
        val (big, small) = when {
            !f.telegram -> tr("Connect Telegram to keep your copies there") to tr("Nothing is kept yet.")
            !f.setUp -> tr("Nothing is backed up yet") to tr("Switch keeps a copy of this phone in your own Telegram, and tells you what you'd lose without it.")
            f.redo != null -> tr("Making a new copy") to tr("The old one is still there.")
            f.lastRun <= 0 -> tr("The first copy hasn't run yet") to tr("Leave the phone on Wi-Fi and charging tonight.")
            old(f) && f.hold == Hold.Stopped -> tr("No copy for {} days", days(f.now - f.lastRun)) to tr("This phone stops apps in the background.")
            old(f) -> age(f.now - f.lastRun).let { tr("Your copy is {}", it) } to tr("After 7 days it doesn't count as safe any more.")
            f.hold == Hold.Paused && open.isNotEmpty() -> verdict(f) to tr("The backup is paused. Continue it in Transfers.")
            f.hold == Hold.Slow -> tr("Telegram is limiting the speed") to if (f.hours > 0) tr("About {} hours left. It goes on by itself.", f.hours) else tr("It goes on by itself.")
            f.hold == Hold.Wifi && f.waiting > 0 -> tr("Waiting for Wi-Fi") to (if (f.waiting == 1) tr("1 photo goes up as soon as it's there.") else tr("{} photos go up as soon as it's there.", f.waiting))
            f.missed != null -> verdict(f) to tr("Not last night: {}", dev.nostafobic.qefto.design.told(f.missed))
            f.offline && open.isNotEmpty() -> verdict(f) to tr("No internet now. It goes on by itself.")
            open.isEmpty() && f.beyond.isEmpty() && (left.isNotEmpty() || f.apart > 0) -> verdict(f) to tr("Left out: {}", (left.map { it.title } + listOfNotNull(f.apart.takeIf { it > 0 }?.let { if (it == 1) tr("1 app") else tr("{} apps", it) })).joinToString(", "))
            else -> verdict(f) to listOfNotNull(tr("Last copy {}", whenText), size).joinToString(" · ")
        }
        val acts = when {
            // Without Telegram a file is the only copy there can be.
            !f.telegram -> listOf(HomeAct.Connect, HomeAct.Emergency)
            !f.setUp -> listOf(HomeAct.SetUp)
            old(f) && f.hold == Hold.Stopped -> listOf(HomeAct.Fix, HomeAct.Check)
            f.hold == Hold.Slow || f.offline && open.isNotEmpty() -> listOf(HomeAct.Check, HomeAct.Emergency)
            else -> listOf(HomeAct.Check, HomeAct.Run)
        }
        return HomeSays(big, small, Piece.entries.associateWith { piece(f, it, fresh) }, acts, open,
            closed = !fresh && f.redo == null && f.lastRun > 0 && open.isEmpty() && left.isEmpty() && f.apart == 0 && f.beyond.isEmpty() && f.said.isEmpty(),
            also = if (fresh || f.redo != null || f.lastRun <= 0 || old(f) || f.beyond.isEmpty()) null else tr("Also: {}", f.beyond.joinToString(", ") { it.title }))
    }

    private fun piece(f: Facts, piece: Piece, fresh: Boolean): PieceSays {
        val p = f.pieces[piece] ?: PieceFacts(on = false)
        val redo = f.redo
        // A new copy fills its tiles as its kinds arrive; what Cloud keeps isn't made anew.
        val part = part(f, piece)
        if (part >= 1f) return PieceSays(1f, Mark.Safe, if (piece == Piece.Folders && p.total > 0) tr("All {}", p.total) else num("%,d".format(java.util.Locale.US, p.total)))
        if (piece in f.cannot) return PieceSays(0f, Mark.Blind, tr("Not possible yet"))
        if (piece in f.out) return PieceSays(part, Mark.Out, tr("Left out"))
        if (piece in f.said) return PieceSays(part, Mark.Said, tr("{} elsewhere", num("%,d".format(java.util.Locale.US, (p.total - p.safe).coerceAtLeast(1)))))
        return PieceSays(part, Mark.Not, when {
            fresh || redo != null && piece != Piece.Photos && piece != Piece.Folders -> tr("Not yet")
            // Before the first copy only what Cloud keeps can have a number.
            f.lastRun <= 0 && piece != Piece.Photos && piece != Piece.Folders -> tr("Not yet")
            old(f) -> age(f.now - f.lastRun)
            p.last in 1 until f.now - TimeUnit.DAYS.toMillis(OLD_DAYS) -> age(f.now - p.last)
            !p.on -> tr("Turned off")
            piece == Piece.Photos -> tr("{} left", num("%,d".format(java.util.Locale.US, (p.total - p.safe).coerceAtLeast(1))))
            p.safe <= 0 && piece != Piece.Folders && piece != Piece.Apps -> tr("Not yet")
            else -> tr("{} of {}", p.safe, p.total)
        })
    }
}
