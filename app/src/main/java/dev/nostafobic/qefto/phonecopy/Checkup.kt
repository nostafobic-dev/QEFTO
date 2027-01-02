package dev.nostafobic.qefto.phonecopy

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Immutable
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.design.msg
import dev.nostafobic.qefto.design.tr
import java.util.concurrent.TimeUnit

/*
 * 3.0.0 (docs/v3/03-checkup.md): one checkup that says whether you can let go of this phone. This file has its rules, without
 * Android, so every answer can be tested. The rule above all: it never says "good to go" while something is open, unseen or
 * skipped, and what was skipped or only said is named as that.
 */

/** One check. [pieces]: its tiles on the phone; [doing]: what it does meanwhile, with its count where it has one; [worst]: what comes first in the answer, the smallest number first. */
enum class CheckId(val key: String, private val called: String, @param:DrawableRes val icon: Int, internal val doing: String, internal val worst: Int, val pieces: List<Piece> = emptyList()) {
    Way("way", msg("Your passphrase"), R.drawable.ic_key, msg("Looking when you last typed it"), 1),
    Telegram("telegram", msg("Telegram"), R.drawable.ic_telegram, msg("Asking Telegram about your devices"), 2),
    Photos("photos", msg("Photos"), R.drawable.ic_image, msg("{} of {} compared with your cloud"), 3, listOf(Piece.Photos)),
    Folders("folders", msg("Folders"), R.drawable.ic_folder, msg("{} of {} folders compared"), 5, listOf(Piece.Folders)),
    People("people", msg("Contacts and calls"), R.drawable.ic_people, msg("{} of {} read back from the copy"), 6, listOf(Piece.Contacts, Piece.Calls)),
    Messages("messages", msg("Messages"), R.drawable.ic_chat, msg("Looking for a copy of them"), 7, listOf(Piece.Messages)),
    Apps("apps", msg("Apps"), R.drawable.ic_apps, msg("{} of {} apps compared"), 9, listOf(Piece.Apps)),
    WhatsApp("whatsapp", "WhatsApp", R.drawable.ic_call, msg("Looking for its own chat backup"), 4),
    Codes("codes", msg("Authenticator apps"), R.drawable.ic_lock, msg("Looking for apps that lock their codes"), 8),
    Google("google", msg("Google's own backup"), R.drawable.ic_google, msg("Qefto can't see this one, so it asks you"), 10),
    Proof("proof", msg("Does it really come back?"), R.drawable.ic_check, msg("Test file {} of {} brought back and compared"), 0);

    val title: String get() = tr(called)

    companion object { fun of(key: String?): CheckId? = entries.firstOrNull { it.key == key } }
}

/** What the one button beside an open check does. */
enum class Fix(private val called: String) {
    Test(msg("Test it")), BackUp(msg("Back up now")), Copy(msg("Copy now")), TurnOn(msg("Turn on")), How(msg("How")), Look(msg("Look")), Save(msg("Save")), Again(msg("Try again"));

    val title: String get() = tr(called)
}

/** How one check came out: its [mark], what it says, and the button that settles it while it's open. */
@Immutable
data class Check(val id: CheckId, val mark: Mark, val words: String, val fix: Fix? = null,
    /** How many things it is: contacts and calls are two on Home, and one question here. */ val things: Int = 1)

/** An account that holds something of this phone; [lock] changes when its passphrase does, so an old test doesn't count for a new one. */
@Immutable
data class Holder(val account: String, val name: String, val lock: String) { val key: String get() = "$account:$lock" }

/** What Telegram says about getting back in without this phone; null where it didn't answer. */
@Immutable
data class Reach(val name: String, val says: dev.nostafobic.qefto.cloud.WayBack?)

/** A kind's newest copy, brought back and compared with the phone: [of] on the phone, [missing] of them not in it. */
@Immutable
data class ReadBack(val of: Int, val missing: Int = 0, val state: State = State.Read) { enum class State { Read, Damaged, Away } }

/** WhatsApp's own chat backup: when it was made (0: none found), and whether its folder's backup is on and complete. */
@Immutable
data class WhatsAppFact(val made: Long, val on: Boolean, val safe: Boolean)

/** Files brought back from the cloud and compared with the phone's own; [damaged]: the names of those that differ. */
@Immutable
data class Proof(val tried: Int, val same: Int, val damaged: List<String> = emptyList(), val away: Boolean = false)

/** An app that keeps something only it can move. */
@Immutable
data class Locked(val pkg: String, val name: String)

/** What a checkup found out besides what's known of the phone anyway ([Known]). A null or a missing part wasn't looked at, and never counts as safe. */
@Immutable
data class Looked(val at: Long, val holders: List<Holder> = emptyList(), val telegram: List<Reach>? = null, val read: Map<CopyKind, ReadBack> = emptyMap(),
    val codes: List<Locked> = emptyList(), val whatsapp: Boolean = false, val google: Boolean = false, val proof: Proof? = null, val photos: Int = 0)

/** What people told the checkup, and when; kept on this phone. */
@Immutable
data class Told(
    /** [Holder.key] to when its passphrase was typed right. */
    val typed: Map<String, Long> = emptyMap(),
    /** What was said to be so: "paper:<holder>", "codes:<app>", "google", "whatsapp", "photos". */
    val said: Map<String, Long> = emptyMap(),
    /** Checks left out on purpose, by key. */
    val skipped: Set<String> = emptySet(),
    /** The last full answer: when, and what was open then. 0: never. */
    val at: Long = 0L, val open: Set<String> = emptySet(),
)

internal object Checkup {
    /** After this long a passphrase that was typed right is asked for again, and what was only said isn't taken for granted any more. */
    private val TYPED = TimeUnit.DAYS.toMillis(180)
    private val SAID = TimeUnit.DAYS.toMillis(90)
    private val OLD = TimeUnit.DAYS.toMillis(Standing.OLD_DAYS)
    /** Telegram's shortest lifetime of an unused account is a month; that's too short for a phone that's away for repair. */
    private const val SHORT_LIFE = 31

    fun saying(told: Told, key: String, now: Long): Boolean = (told.said[key] ?: 0L).let { it > 0 && now - it < SAID }

    /** Which checks matter on this phone, in the order they run. What isn't here isn't on the phone. */
    fun plan(looked: Looked): List<CheckId> = CheckId.entries.filter {
        when (it) { CheckId.WhatsApp -> looked.whatsapp; CheckId.Codes -> looked.codes.isNotEmpty(); CheckId.Google -> looked.google; else -> true }
    }

    /** [kinds]: for [CheckId.People], which of the two; the walk comes past them one after the other. */
    fun check(id: CheckId, known: Known, book: SwitchState, looked: Looked, now: Long, allowed: (CopyKind) -> Boolean, can: Set<CopyKind>, kinds: List<CopyKind> = PEOPLE): Check? {
        val told = book.checked
        val skipped = id.key in told.skipped
        /** Open; or, where it was skipped on purpose, named as that. */
        fun open(words: String, fix: Fix) = if (skipped) Check(id, Mark.Out, words) else Check(id, Mark.Not, words, fix)
        fun safe(words: String) = Check(id, Mark.Safe, words)
        fun said(words: String) = Check(id, Mark.Said, words)
        return when (id) {
            CheckId.Way -> way(looked, told, now, ::safe, ::said, ::open)
            CheckId.Telegram -> telegram(looked, ::safe, ::open)
            CheckId.Photos -> {
                val p = known.facts.pieces[Piece.Photos] ?: PieceFacts()
                val left = (p.total - p.safe).coerceAtLeast(0)
                when {
                    !known.files -> open(tr("Android hasn't allowed Qefto to look"), Fix.Look)
                    left == 0 -> safe(if (p.total == 0) tr("There are none on this phone") else tr("{} · all safe", count(p.total)))
                    saying(told, "photos", now) -> said(if (left == 1) tr("1 is somewhere else, you said") else tr("{} are somewhere else, you said", count(left)))
                    Piece.Photos in book.out -> Check(id, Mark.Out, tr("{} not in the cloud", count(left)))
                    // Backing up now only helps those in a folder that's backed up.
                    else -> open(tr("{} not in the cloud yet", count(left)), if (known.outside == 0) Fix.BackUp else Fix.Look)
                }
            }
            CheckId.Folders -> {
                val folders = known.counted
                val off = folders.filterNot { it.on }
                val waiting = folders.filter { it.on }.sumOf { it.others }
                when {
                    !known.files -> open(tr("Android hasn't allowed Qefto to look"), Fix.Look)
                    off.isEmpty() && waiting == 0 -> safe(when (folders.size) { 0 -> tr("There are none worth keeping"); 1 -> tr("1 folder · all safe"); else -> tr("{} folders · all safe", folders.size) })
                    Piece.Folders in book.out -> Check(id, Mark.Out, if (off.size == 1) tr("{} isn't backed up", off[0].name) else if (off.isNotEmpty()) tr("{} folders aren't backed up", off.size) else tr("Left out"))
                    off.size == 1 -> open(tr("{} isn't backed up", off[0].name), Fix.TurnOn)
                    off.isNotEmpty() -> open(tr("{} folders aren't backed up", off.size), Fix.Look)
                    else -> open(if (waiting == 1) tr("1 file is still on its way") else tr("{} files are still on their way", count(waiting)), Fix.BackUp)
                }
            }
            CheckId.People -> people(kinds, known, book, looked, allowed, ::safe, ::open).copy(things = id.pieces.count { it in Standing.open(known.facts) }.coerceAtLeast(1))
            CheckId.Messages -> {
                val p = known.facts.pieces[Piece.Messages] ?: PieceFacts()
                when {
                    CopyKind.Messages in can && Standing.part(known.facts, Piece.Messages) >= 1f -> safe(tr("{} · all safe", count(p.total)))
                    // Nobody can settle it, so it isn't counted; the answer still names it (N-455).
                    CopyKind.Messages !in can -> Check(id, Mark.Blind, tr("Not possible yet"))
                    Piece.Messages in book.out -> Check(id, Mark.Out, tr("Left out"))
                    CopyKind.Messages !in book.on -> open(tr("Turned off"), Fix.Look)
                    else -> open(tr("Not in the copy yet"), Fix.Copy)
                }
            }
            CheckId.Apps -> apps(known, book, can, ::safe, ::open)
            CheckId.WhatsApp -> {
                val w = known.whatsapp
                when {
                    w != null && w.safe && w.made > 0 && now - w.made < OLD -> safe(tr("Chat backup from {}", whenText(w.made, now)))
                    saying(told, "whatsapp", now) -> said(tr("Its chats are in a backup of their own"))
                    w == null -> open(tr("Qefto can't see its chat backup"), Fix.How)
                    !w.on -> open(tr("Its folder isn't backed up"), Fix.TurnOn)
                    w.made <= 0 -> open(tr("It has no chat backup yet"), Fix.How)
                    now - w.made >= OLD -> open(tr("Its chat backup is {}", Standing.age(now - w.made)), Fix.How)
                    else -> open(tr("Its newest files are still on their way"), Fix.BackUp)
                }
            }
            CheckId.Codes -> if (looked.codes.all { saying(told, "codes:${it.pkg}", now) }) said(tr("The codes are moved or exported")) else open(tr("Qefto can't copy the codes"), Fix.How)
            CheckId.Google -> if (saying(told, "google", now)) said(tr("It's on")) else open(tr("Is it on? It brings back some apps' data"), Fix.Look)
            CheckId.Proof -> {
                val p = looked.proof
                when {
                    p == null || p.tried == 0 && !p.away -> open(tr("There's nothing in the cloud to try yet"), Fix.Again)
                    p.damaged.isNotEmpty() -> open(if (p.damaged.size == 1) tr("“{}” didn't come back the same", p.damaged[0]) else tr("{} of {} files didn't come back the same", p.damaged.size, p.tried), Fix.Look)
                    p.away || p.same < p.tried -> open(tr("Telegram didn't answer. Is the phone online?"), Fix.Again)
                    else -> safe(if (p.tried == 1) tr("1 file came back the same") else tr("{} files came back the same", p.tried))
                }
            }
        }
    }

    private fun way(looked: Looked, told: Told, now: Long, safe: (String) -> Check, said: (String) -> Check, open: (String, Fix) -> Check): Check {
        val typed = looked.holders.filter { h -> (told.typed[h.key] ?: 0L).let { it > 0 && now - it < TYPED } }
        val left = looked.holders - typed.toSet()
        val paper = left.filter { saying(told, "paper:${it.key}", now) }
        val open = left - paper.toSet()
        return when {
            looked.holders.isEmpty() -> open(tr("Your cloud isn't open"), Fix.Again)
            open.isNotEmpty() -> open(if (looked.holders.size == 1) tr("Not tested") else tr("Not tested: {}", open.joinToString(", ") { it.name }), Fix.Test)
            paper.isNotEmpty() -> said(tr("The recovery key is on paper"))
            else -> safe(tr("You can get in without this phone"))
        }
    }

    /** The worst of the accounts speaks; with several, by name. */
    private fun telegram(looked: Looked, safe: (String) -> Check, open: (String, Fix) -> Check): Check {
        val all = looked.telegram.orEmpty()
        fun named(r: Reach, words: String) = if (all.size > 1) "${r.name}: $words" else words
        all.firstOrNull { it.says == null }?.let { return open(tr("Telegram didn't answer. Is the phone online?"), Fix.Again) }
        if (all.isEmpty()) return open(tr("Telegram didn't answer. Is the phone online?"), Fix.Again)
        all.firstOrNull { it.says!!.others == 0 }?.let { return open(named(it, tr("Open on no other device")), Fix.How) }
        all.firstOrNull { it.says!!.password && !it.says.email }?.let { return open(named(it, tr("Two-step password without a recovery email")), Fix.How) }
        all.firstOrNull { it.says!!.days in 1..SHORT_LIFE }?.let { return open(named(it, tr("Deleted after {} days without use", it.says!!.days)), Fix.How) }
        val others = all.minOf { it.says!!.others }
        val devices = if (others == 1) tr("Open on 1 other device") else tr("Open on {} other devices", others)
        return safe(if (all.all { it.says!!.password }) tr("{}, two-step password on", devices) else devices)
    }

    private val PEOPLE = listOf(CopyKind.Contacts, CopyKind.Calls)

    /** Contacts and calls together, or one of them. A kind that's left out is named; the other one still has to be right. */
    private fun people(kinds: List<CopyKind>, known: Known, book: SwitchState, looked: Looked, allowed: (CopyKind) -> Boolean, safe: (String) -> Check, open: (String, Fix) -> Check): Check {
        fun whole(k: CopyKind): Boolean = k in book.on && allowed(k) && Standing.part(known.facts, k.piece) >= 1f && looked.read[k]?.let { it.state == ReadBack.State.Read && it.missing == 0 } == true
        val asked = kinds.filterNot { it.piece in book.out && !whole(it) }
        val out = kinds - asked.toSet()
        val off = asked.filter { it !in book.on || !allowed(it) }
        fun words(list: List<CopyKind>, both: String, contacts: String, calls: String) = if (list.size > 1) both else if (list[0] == CopyKind.Contacts) contacts else calls
        if (asked.isEmpty()) return Check(CheckId.People, Mark.Out, tr("Left out"))
        if (off.isNotEmpty()) return open(words(off, tr("Turned off"), tr("Contacts are turned off"), tr("Calls are turned off")), Fix.TurnOn)
        for (k in asked) {
            val r = looked.read[k]
            when {
                book.kinds[k] == null -> return open(words(listOf(k), "", tr("Contacts aren't copied yet"), tr("Calls aren't copied yet")), Fix.Copy)
                r == null || r.state == ReadBack.State.Away -> return open(tr("Telegram didn't answer. Is the phone online?"), Fix.Again)
                r.state == ReadBack.State.Damaged -> return open(words(listOf(k), "", tr("The copy of your contacts is damaged"), tr("The copy of your calls is damaged")), Fix.Copy)
                r.missing > 0 -> return open(if (k == CopyKind.Contacts) (if (r.missing == 1) tr("1 contact isn't in the copy yet") else tr("{} contacts aren't in the copy yet", count(r.missing)))
                    else (if (r.missing == 1) tr("1 call isn't in the copy yet") else tr("{} calls aren't in the copy yet", count(r.missing))), Fix.Copy)
                !whole(k) -> return open(tr("The last copy is too old"), Fix.Copy)
            }
        }
        val n = asked.map { count(looked.read.getValue(it).of) }
        if (out.isNotEmpty()) return Check(CheckId.People, Mark.Out, words(out, "", tr("Contacts are left out"), tr("Calls are left out")))
        return safe(if (n.size == 1) tr("{} · all safe", n[0]) else tr("{} and {} · all safe", n[0], n[1]))
    }

    /** All in the list, and those no store has also saved. Stricter than Home, as with the calls: an app that came since the last list is named too. */
    private fun apps(known: Known, book: SwitchState, can: Set<CopyKind>, safe: (String) -> Check, open: (String, Fix) -> Check): Check {
        val alone = known.apps.filter { it.missing }
        val lost = alone.filterNot { it.out }
        val late = known.apps.count { it.fresh && !it.out }
        val full = CopyKind.Apps in can && CopyKind.Apps in book.on && Standing.part(known.facts, Piece.Apps) >= 1f
        fun out(words: String) = Check(CheckId.Apps, Mark.Out, words)
        return when {
            full && alone.isEmpty() && late == 0 -> safe(tr("{} · all safe", count(known.facts.pieces.getValue(Piece.Apps).total)))
            Piece.Apps in book.out -> out(tr("Left out"))
            CopyKind.Apps !in can -> open(tr("Not in the copy yet"), Fix.Look)
            CopyKind.Apps !in book.on -> open(tr("Turned off"), Fix.Look)
            book.kinds[CopyKind.Apps] == null -> open(tr("Not in the copy yet"), Fix.Copy)
            lost.size == 1 -> open(tr("{} isn't from a store, and isn't saved", lost[0].entry.label), Fix.Save)
            lost.isNotEmpty() -> open(tr("{} not from a store, not saved", lost.size), Fix.Save)
            !full -> open(tr("The last copy is too old"), Fix.Copy)
            late > 0 -> open(if (late == 1) tr("1 app isn't on the list yet") else tr("{} apps aren't on the list yet", late), Fix.Copy)
            else -> out(if (alone.size == 1) tr("{} is left out", alone[0].entry.label) else tr("{} apps are left out", alone.size))
        }
    }

    /**
     * What Home counts: the pieces on the phone, and what the last checkup found open besides them, so that the two say the same
     * number (N-456). Of a piece itself the checkup only counts more until the next copy: it also names the call of an hour ago.
     */
    fun home(known: Known, book: SwitchState, now: Long = System.currentTimeMillis()): Facts {
        val told = book.checked
        val said = if (saying(told, "photos", now)) setOf(Piece.Photos) else emptySet()
        val facts = known.facts.copy(said = said)
        val open = Standing.open(facts)
        return facts.copy(beyond = CheckId.entries.filter { id ->
            when {
                id.key in told.skipped -> false
                // A checkup by an earlier version called messages open.
                id.pieces.isNotEmpty() && id.pieces.all { it in facts.cannot } -> false
                id == CheckId.WhatsApp -> known.hasWhatsApp && check(id, known, book, Looked(now, whatsapp = true), now, { true }, emptySet())?.mark == Mark.Not
                id.key !in told.open -> false
                id.pieces.isEmpty() -> true
                else -> told.at > book.lastRun && id.pieces.none { it in open || it in book.out || it in said }
            }
        })
    }

    /** The answer, worst first. */
    fun answer(checks: List<Check>): Answer = Answer(checks.filter { it.mark == Mark.Not }.sortedBy { it.id.worst }, checks.filter { it.mark == Mark.Out }, checks.filter { it.mark == Mark.Said }, checks.filter { it.mark == Mark.Safe }, checks.filter { it.mark == Mark.Blind })

    /** What's open now that wasn't at the last answer, and that no later copy settles by itself: worth a word, not the photos of today. */
    fun worse(before: Set<String>, now: Answer): List<Check> = now.open.filter { it.id.key !in before && it.fix != Fix.BackUp && it.fix != Fix.Copy && it.fix != Fix.Save && it.fix != Fix.Again }
}

@Immutable
data class Answer(val open: List<Check>, val skipped: List<Check>, val said: List<Check>, val safe: List<Check>,
    /** What Qefto can't copy yet: never counted, always named. */ val cannot: List<Check> = emptyList()) {
    /** The plain "good to go": nothing open, nothing skipped, and something was checked. */
    val good: Boolean get() = open.isEmpty() && skipped.isEmpty() && safe.isNotEmpty()
    val big: String get() = when {
        open.sumOf { it.things } == 1 -> tr("1 thing isn't safe yet")
        open.isNotEmpty() -> tr("{} things aren't safe yet", open.sumOf { it.things })
        skipped.isNotEmpty() -> tr("Good to go, except {} you skipped", skipped.size)
        else -> tr("You're good to go")
    }
    val small: String get() = when {
        open.isNotEmpty() -> tr("Worst first. Tap one to see more.")
        skipped.isNotEmpty() -> skipped.joinToString(", ") { it.id.title }
        cannot.any { it.id == CheckId.Messages } -> tr("Everything Qefto can check is safe. Only your messages stay on this phone: Android keeps them from other apps.")
        else -> tr("Everything Qefto can check is safe, and you answered the rest.")
    }
}
