package dev.nostafobic.qefto.phonecopy

import android.Manifest
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.AccountRow
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.at
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.cloud.CloudAccounts
import dev.nostafobic.qefto.cloud.CloudEngine
import dev.nostafobic.qefto.cloud.SafeLock
import dev.nostafobic.qefto.cloud.awaitReady
import dev.nostafobic.qefto.cloud.knownIndex
import dev.nostafobic.qefto.cloud.named
import dev.nostafobic.qefto.cloud.resume
import dev.nostafobic.qefto.design.ButtonKind
import dev.nostafobic.qefto.design.ButtonRow
import dev.nostafobic.qefto.design.ChoiceRow
import dev.nostafobic.qefto.design.EmptyState
import dev.nostafobic.qefto.design.GlassButton
import dev.nostafobic.qefto.design.GlassDialog
import dev.nostafobic.qefto.design.GlassDivider
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.GlassProgress
import dev.nostafobic.qefto.design.GlassSegmented
import dev.nostafobic.qefto.design.GlassToggle
import dev.nostafobic.qefto.design.LocalToast
import dev.nostafobic.qefto.design.Note
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoIcon
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.SectionCard
import dev.nostafobic.qefto.design.SkeletonRow
import dev.nostafobic.qefto.design.ToggleRow
import dev.nostafobic.qefto.design.dayText
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.ui.shell.Destination
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.PageIntro
import dev.nostafobic.qefto.ui.shell.QeftoPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The kinds this build can copy. */
private val kinds: List<CopyKind> get() = PhoneCopy.sources.map { it.kind }

// ---- My data ---------------------------------------------------------------------------------------------------------------

@Composable
internal fun DataPage(known: Known?, book: SwitchState, go: (Destination) -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val ask = rememberAsk { got ->
        if (got.isEmpty()) toast.show(tr("Android didn't allow it. You can change that in Android's settings for Qefto."), error = true)
        else { SwitchBook.update(context) { s -> s.copy(on = s.on + got, out = s.out - got.map { it.piece }.toSet()) }; copyNow(context, toast) }
    }
    QeftoPage {
        LargeTitle(tr("My data"), intro = PageIntro("switch.data", tr("Only counts are shown. Opening a copy asks for your fingerprint or screen lock.")))
        if (!book.setUp) { GlassPanel { ThingRow(tr("Nothing is kept yet."), { Well(R.drawable.ic_phone) }) { GlassButton(tr("Set up"), { open(Inner.SETUP) }, kind = ButtonKind.Primary) } }; GlassPanel { EmergencyRow { open(Inner.EMERGENCY) } }; return@QeftoPage }
        // Apps have a tab of their own.
        kinds.filter { it != CopyKind.Apps }.forEach { kind ->
            val on = kind in book.on
            val has = book.kinds[kind]
            GlassPanel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
                    Well(kind.icon)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
                        QeftoText(kind.title, style = Qefto.type.headline)
                        when {
                            !on -> Note(tr("Off. Nothing new is kept; older copies stay."))
                            permission(kind)?.let { !granted(context, it) } == true -> Marked(Mark.Not, tr("Android hasn't allowed Qefto to read them"))
                            has == null -> Marked(Mark.Not, tr("Not copied yet"))
                            known != null && Standing.part(known.facts, kind.piece) < 1f -> Marked(Mark.Not, "${count(has.count)} · ${whenText(has.at)}")
                            else -> Marked(Mark.Safe, "${count(has.count)} · ${whenText(has.at)}")
                        }
                    }
                    GlassToggle(on && permission(kind)?.let { granted(context, it) } != false, { want ->
                        if (want) ask(setOf(kind)) else SwitchBook.update(context) { it.copy(on = it.on - kind) }
                    }, Modifier.semantics { contentDescription = tr("Keep {}", kind.title) })
                }
                if (kind == CopyKind.Calls && on) { GlassDivider(); ToggleRow(tr("Keep deleted calls"), null, book.keepDeletedCalls, { v -> SwitchBook.update(context) { it.copy(keepDeletedCalls = v) } }) }
                if (has != null) { GlassDivider(); ThingRow(tr("Older copies"), onClick = { open(Inner.COPIES + kind.key) }) }
            }
        }
        GlassPanel {
            val p = known?.facts?.pieces?.get(Piece.Photos)
            ThingRow(tr("Photos and folders"), { Well(R.drawable.ic_image) }, { if (p != null) { if (p.total > 0 && p.safe >= p.total) Marked(Mark.Safe, tr("All safe, in Cloud")) else Marked(Mark.Not, tr("{} of {} photos are safe", count(p.safe), count(p.total))) } }, { go(Destination.CloudSettings) })
        }
        GlassPanel { KeptRow(book) { open(Inner.ACCOUNT) } }
    }
}

@Composable
private fun KeptRow(book: SwitchState, open: () -> Unit) {
    val context = LocalContext.current
    val cloud = remember(book.account) { Cloud.of(context, SwitchBook.account(context, book)) }
    val profile by cloud.profile.collectAsState()
    ThingRow(tr("Where this phone is kept"), { Well(R.drawable.ic_telegram) }, { Note(profile?.at() ?: tr("Telegram")) }, open)
}

// ---- A kind's copies ---------------------------------------------------------------------------------------------------------

/** This phone's copies of [kind], in every account they're in, newest first. */
private fun copiesOf(context: Context, id: String, kind: CopyKind): List<Pair<String, PhoneCopyFile>> = CloudAccounts.all(context)
    .flatMap { account -> Cloud.of(context, account).knownIndex()?.let { PhoneSets.copies(it, id, kind) }.orEmpty().map { account to it } }.sortedByDescending { it.second.at }

@Composable
internal fun CopiesPage(kind: CopyKind, known: Known?, back: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val book by remember { SwitchBook.state(context) }.collectAsState()
    var round by remember { mutableIntStateOf(0) }
    val copies = remember(kind, known, book, round) { copiesOf(context, book.id, kind) }
    var asked by remember { mutableStateOf<Pair<String, PhoneCopyFile>?>(null) }
    var opened by remember { mutableStateOf<Opened?>(null) }
    var opening by remember { mutableStateOf<String?>(null) }
    opened?.let { o -> OpenedCopy(o) { opened = null }; return }
    QeftoPage {
        LargeTitle(kind.title, summary = if (kind == CopyKind.Calls) tr("One history that only grows: a call deleted on the phone stays in it.") else tr("The last 30 copies are kept, so a wrong delete can be undone weeks later."), onBack = back)
        if (copies.isEmpty()) EmptyState(kind.icon, tr("No copies yet"), tr("The first one comes with the next check."))
        else GlassPanel { copies.forEachIndexed { i, one ->
            if (i > 0) GlassDivider()
            ThingRow(whenText(one.second.at).replaceFirstChar { it.uppercase() }, { Well(R.drawable.ic_schedule) }, { Note(listOfNotNull(counted(kind, one.second.count), tr("Kept for good").takeIf { one.second.kept }).joinToString(" · ")) }, { asked = one })
        } }
    }
    asked?.let { (account, copy) ->
        GlassDialog({ asked = null }, whenText(copy.at).replaceFirstChar { it.uppercase() }, actions = {
            GlassButton(if (opening == copy.node.id) tr("Opening") else tr("Open"), {
                SafeLock.confirm(context, tr("Open this copy")) { yes, why ->
                    if (!yes) { why?.let { toast.show(it, error = true) }; return@confirm }
                    opening = copy.node.id
                    scope.launch {
                        val read = runCatching { read(context, account, copy) }
                        opening = null
                        read.onSuccess { opened = it; asked = null }.onFailure { toast.show(tr("Couldn't open this copy. Check the internet and try again."), error = true) }
                    }
                }
            }, icon = R.drawable.ic_eye, kind = ButtonKind.Primary, enabled = opening == null)
        }) {
            Note(counted(kind, copy.count))
            ToggleRow(tr("Keep this copy for good"), tr("Cleaning up never deletes it then."), copy.kept, { on ->
                scope.launch {
                    runCatching { engine(context, account)?.let { PhoneSets.keep(it, copy, on) } ?: error("") ; Cloud.of(context, account).changed() }
                        .onFailure { toast.show(tr("Couldn't change it. Check the internet and try again."), error = true) }
                    round++; asked = copiesOf(context, book.id, kind).firstOrNull { it.second.node.id == copy.node.id }
                }
            })
        }
    }
}

internal fun counted(kind: CopyKind, n: Int): String = when (kind) {
    CopyKind.Contacts -> if (n == 1) tr("1 contact") else tr("{} contacts", count(n))
    CopyKind.Calls -> if (n == 1) tr("1 call") else tr("{} calls", count(n))
    CopyKind.Messages -> if (n == 1) tr("1 message") else tr("{} messages", count(n))
    CopyKind.Apps -> if (n == 1) tr("1 app") else tr("{} apps", count(n))
}

private suspend fun engine(context: Context, account: String): CloudEngine? = Cloud.of(context, account).let { c -> c.engine ?: run { c.resume(); if (c.awaitReady(60_000)) c.engine else null } }

/** A copy that was opened, and what's in it that the phone doesn't have now. */
internal sealed interface Opened {
    val at: Long
    data class People(override val at: Long, val all: List<Person>, val gone: List<Person>, val came: List<Person>) : Opened
    data class Calls(override val at: Long, val all: List<Call>, val gone: List<Call>) : Opened
}

private suspend fun read(context: Context, account: String, copy: PhoneCopyFile): Opened? = withContext(Dispatchers.IO) {
    val bytes = PhoneSets.read(engine(context, account) ?: throw java.io.IOException(), copy.node)
    when (copy.kind) {
        CopyKind.Contacts -> {
            val then = ContactsFile.read(bytes)
            val now = if (ContactsCopy.allowed(context)) ContactsCopy.people(context, pictures = false) else emptyList()
            val (came, gone) = ContactsFile.changes(then, now)
            Opened.People(copy.at, then, gone, came)
        }
        CopyKind.Calls -> {
            val then = CallsFile.read(bytes)
            val now = if (CallsCopy.allowed(context)) CallsCopy.calls(context).mapTo(HashSet()) { it.key } else emptySet<String>()
            Opened.Calls(copy.at, then, then.filter { it.key !in now })
        }
        else -> null
    }
}

/** An opened copy: what changed since, and bringing back what's gone: all of it or some. */
@Composable
internal fun OpenedCopy(opened: Opened, back: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf<Float?>(null) }
    val picked = remember(opened) { mutableStateOf(emptySet<Int>()) }
    val done = remember(opened) { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-vcard")) { uri: Uri? ->
        if (uri != null && opened is Opened.People) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(VCard.write(opened.all).toByteArray()) } }.isSuccess }
            if (ok) toast.show(tr("Saved {} contacts as a file", count(opened.all.size))) else toast.show(tr("Couldn't save the file."), error = true)
        }
    }
    val restore: () -> Unit = {
        scope.launch {
            working = 0f
            runCatching {
                when (opened) {
                    is Opened.People -> opened.gone.filterIndexed { i, _ -> picked.value.isEmpty() || i in picked.value }.let { some ->
                        // Chosen by hand: also those a Google account would bring, since it didn't.
                        ContactsCopy.bringBack(context, some, withGoogle = true) { n -> working = n / some.size.toFloat() }.let { if (it.back == 1) tr("1 contact is back") else tr("{} contacts are back", count(it.back)) }
                    }
                    is Opened.Calls -> CallsCopy.bringBack(context, opened.gone) { n -> working = n / opened.gone.size.toFloat() }.let { if (it.back == 1) tr("1 call is back") else tr("{} calls are back", count(it.back)) }
                }
            }.onSuccess { toast.show(it); done.value = true }.onFailure { toast.show(tr("Couldn't bring them back: {}", tr("Android refused it")), error = true) }
            working = null
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) restore() else toast.show(tr("Android didn't allow it. You can change that in Android's settings for Qefto."), error = true) }
    val gone = when (opened) { is Opened.People -> opened.gone.size; is Opened.Calls -> opened.gone.size }
    androidx.activity.compose.BackHandler { back() }
    QeftoPage {
        LargeTitle(whenText(opened.at).replaceFirstChar { it.uppercase() }, summary = when (opened) { is Opened.People -> counted(CopyKind.Contacts, opened.all.size); is Opened.Calls -> counted(CopyKind.Calls, opened.all.size) }, onBack = back)
        GlassPanel {
            QeftoText(when {
                done.value -> tr("They're back on the phone")
                gone == 0 -> tr("Nothing in it is missing from the phone")
                opened is Opened.People -> if (gone == 1) tr("1 contact isn't on the phone any more") else tr("{} contacts aren't on the phone any more", count(gone))
                else -> if (gone == 1) tr("1 call isn't on the phone any more") else tr("{} calls aren't on the phone any more", count(gone))
            }, style = Qefto.type.headline)
            if (opened is Opened.People && opened.came.isNotEmpty()) Note(if (opened.came.size == 1) tr("1 was added since") else tr("{} were added since", count(opened.came.size)))
            if (opened is Opened.People && !done.value) opened.gone.take(PEOPLE).forEachIndexed { i, person ->
                dev.nostafobic.qefto.design.TickRow(person.name.ifBlank { tr("No name") }, person.numbers.firstOrNull() ?: person.mails.firstOrNull().orEmpty(),
                    if (picked.value.isEmpty() || i in picked.value) androidx.compose.ui.state.ToggleableState.On else androidx.compose.ui.state.ToggleableState.Off,
                    { picked.value = (picked.value.ifEmpty { opened.gone.indices.toSet() }).let { if (i in it) it - i else it + i } }, quiet = true) { Well(person.from.icon) }
            }
            if (opened is Opened.People && !done.value && opened.gone.size > PEOPLE) Note(tr("and {} more", count(opened.gone.size - PEOPLE)))
            working?.let { GlassProgress(it, Modifier.fillMaxWidth()) }
            if (gone > 0 && !done.value) GlassButton(tr("Bring back"), {
                val need = if (opened is Opened.People) Manifest.permission.WRITE_CONTACTS else Manifest.permission.WRITE_CALL_LOG
                if (granted(context, need)) restore() else ask.launch(need)
            }, Modifier.fillMaxWidth(), icon = R.drawable.ic_history, kind = ButtonKind.Primary, enabled = working == null)
            Note(tr("Nothing on the phone is changed, and nobody doubles."))
        }
        if (opened is Opened.People) GlassPanel { ThingRow(tr("Save as a file"), { Well(R.drawable.ic_file) }, { Note(tr("A normal .vcf that every phone reads. It isn't encrypted.")) }, { save.launch("Qefto contacts.vcf") }) }
    }
}

private const val PEOPLE = 30

// ---- Where this phone is kept ------------------------------------------------------------------------------------------------

/** One Telegram account for everything, or one of its own for Switch's copies (docs/v3/02-switch-home.md › Where this phone is kept). */
@Composable
internal fun AccountPage(book: SwitchState, go: (Destination) -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val accounts = dev.nostafobic.qefto.rememberAccounts()
    val first = accounts.first()
    val now = SwitchBook.account(context, book)
    var own by rememberSaveable { mutableStateOf(now != first) }
    var pick by rememberSaveable { mutableStateOf(now.takeIf { it != first } ?: accounts.getOrNull(1)) }
    val from = remember(now) { Cloud.of(context, now) }
    val to = pick?.takeIf { own && it in accounts } ?: first
    QeftoPage {
        LargeTitle(tr("Where this phone is kept"), onBack = back)
        GlassPanel { Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xs)) {
            ChoiceRow(R.drawable.ic_cloud, tr("With my cloud"), tr("One Telegram account for everything"), !own, { own = false })
            ChoiceRow(R.drawable.ic_telegram, tr("In an account of its own"), tr("Contacts, calls, messages and apps, apart from your photos"), own, { own = true })
        } }
        if (own) GlassPanel {
            QeftoText(tr("Which account?"), style = Qefto.type.headline)
            Column(Modifier.selectableGroup()) { accounts.filter { it != first }.forEach { id -> AccountRow(id, id == pick) { pick = id } } }
            ThingRow(tr("Add an account"), { Well(R.drawable.ic_add) }, { Note(tr("In You › Settings › Cloud. Sign in with another number, then come back here.")) }, { go(Destination.CloudSettings) })
        }
        if (to != now && (!own || pick != null)) {
            val target = remember(to) { Cloud.of(context, to) }
            GlassPanel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(QeftoSpace.s)) {
                    QeftoText("", Modifier.weight(1.1f))
                    QeftoText(tr("{} has", from.named), Modifier.weight(1f), style = Qefto.type.label, maxLines = 2)
                    QeftoText(tr("{} gets", target.named), Modifier.weight(1f), style = Qefto.type.label, maxLines = 2)
                }
                book.on.filter { it in kinds }.forEach { kind ->
                    GlassDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(QeftoSpace.s), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1.1f), horizontalArrangement = Arrangement.spacedBy(QeftoSpace.s), verticalAlignment = Alignment.CenterVertically) { QeftoIcon(kind.icon, null, size = 18.dp, tint = QeftoColors.Muted); QeftoText(kind.title, style = Qefto.type.callout, maxLines = 1) }
                        val has = book.kinds[kind]
                        Column(Modifier.weight(1f)) { if (has != null) Marked(Mark.Safe, count(has.count)) else Note("–") }
                        QeftoText(if (has != null) tr("New ones") else tr("All of them"), Modifier.weight(1f), style = Qefto.type.callout)
                    }
                }
            }
            GlassPanel {
                ThingRow(tr("Nothing goes up twice"), { Well(R.drawable.ic_swap) }, { Note(tr("What's in the first account stays there. Only what it doesn't have goes to the new one.")) })
                GlassDivider()
                ThingRow(tr("You'll need both to bring this phone back"), { Well(R.drawable.ic_key) }, { Note(tr("Each has its own passphrase. Each copy names the other account, so a new phone asks for both.")) })
            }
            GlassButton(if (own) tr("Use both") else tr("Use one again"), {
                SwitchBook.keepIn(context, to); CameraBackup.ensureScheduled(context); PhoneCopy.now(context)
                toast.show(tr("New copies go to {} from now on.", target.named)); back()
            }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary)
        }
    }
}

// ---- The first setup --------------------------------------------------------------------------------------------------------

@Composable
internal fun SetupPage(known: Known?, book: SwitchState, go: (Destination) -> Unit, back: () -> Unit, /** An older phone's set that goes once this one is complete. */ replaces: String = "") {
    val context = LocalContext.current
    val toast = LocalToast.current
    var on by remember { mutableStateOf(kinds.toSet()) }
    val ask = rememberAsk { got ->
        // A no is fine: the kind stays on, and Home says what it's waiting for.
        SwitchBook.setUp(context, on, replaces)
        CameraBackup.schedule(context)
        if (got.size < on.size) { PhoneCopy.now(context); toast.show(tr("Android didn't allow all of it. Home says what's missing.")) } else copyNow(context, toast)
        back()
    }
    QeftoPage {
        LargeTitle(tr("What should Qefto keep?"), onBack = back)
        GlassPanel {
            kinds.forEachIndexed { i, kind ->
                if (i > 0) GlassDivider()
                ToggleRow(kind.title, when (kind) {
                    CopyKind.Contacts -> tr("Names, numbers, addresses, birthdays and pictures. Android asks next whether Qefto may read them.")
                    CopyKind.Calls -> tr("Who called, when and how long. Android asks next whether Qefto may read them.")
                    CopyKind.Apps -> tr("The list every day, and their files, so they can come back. Their own data needs root.")
                    CopyKind.Messages -> null
                }, kind in on, { want -> on = if (want) on + kind else on - kind }, icon = kind.icon)
            }
        }
        GlassPanel { ThingRow(tr("Photos and folders"), { Well(R.drawable.ic_image) }, {
            val p = known?.facts?.pieces?.get(Piece.Photos)
            if (p != null && p.total > 0 && p.safe >= p.total) Marked(Mark.Safe, tr("All safe, in Cloud")) else Note(tr("You choose them in Folder backup, in Cloud's settings."))
        }, { go(Destination.CloudSettings) }) }
        GlassPanel {
            ThingRow(tr("Everything is encrypted on this phone first"), { Well(R.drawable.ic_lock) }, { Note(tr("It goes to your own Telegram cloud. Without your passphrase or recovery key, nobody can open it.")) })
            GlassDivider()
            ThingRow(tr("It runs by itself"), { Well(R.drawable.ic_schedule) }, { Note(tr("With Cloud's hourly check, on Wi-Fi. Leave the phone charging on the first night.")) })
        }
        GlassButton(tr("Start"), { ask(on) }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, enabled = on.isNotEmpty())
    }
}

// ---- You › Settings › Switch -------------------------------------------------------------------------------------------------

/** What this phone is called in Switch; an empty name gives it its model's again. */
@Composable
internal fun NameSheet(now: String, close: () -> Unit, done: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(now) }
    GlassDialog(close, tr("Name this phone"), actions = {
        GlassButton(tr("Cancel"), close, icon = R.drawable.ic_close, kind = ButtonKind.Quiet)
        GlassButton(tr("Save"), { done(name) }, kind = ButtonKind.Primary)
    }) {
        dev.nostafobic.qefto.design.GlassField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), placeholder = remember { SwitchBook.phoneLabel() })
        Note(tr("You see it here, and on your next phone when it asks which one to bring back. Its model stays under it."))
    }
}

@Composable
internal fun SwitchSettingsPage(book: SwitchState, go: (Destination) -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var shared by remember { mutableStateOf(CameraBackup.settings(context)) }
    var deleting by remember { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    if (naming) NameSheet(book.label, { naming = false }) { name ->
        naming = false
        SwitchBook.rename(context, name)
        CameraBackup.runNow(context)
    }
    QeftoPage {
        LargeTitle(tr("Settings"), intro = PageIntro("switch.settings", tr("How often Switch copies this phone, and where to.")))
        if (!book.setUp) { GlassPanel { ThingRow(tr("Switch isn't set up yet"), { Well(R.drawable.ic_phone) }) { GlassButton(tr("Set up"), { open(Inner.SETUP) }, kind = ButtonKind.Primary) } }; GlassPanel { EmergencyRow { open(Inner.EMERGENCY) } }; return@QeftoPage }
        val model = remember { SwitchBook.phoneLabel() }
        GlassPanel { ThingRow(book.label, { Well(R.drawable.ic_phone) }, { Note(if (book.label == model) tr("Give this phone a name of its own") else model) }, { naming = true }) }
        SectionCard(tr("When"), detail = tr("It joins Cloud's hourly check and looks only when it's time."), icon = R.drawable.ic_schedule) {
            GlassSegmented(Every.entries.map { it to it.title }, book.every, { v -> SwitchBook.update(context) { it.copy(every = v) } }, Modifier.fillMaxWidth())
            if (book.every == Every.Auto) Note(tr("Calls every 3 hours, the rest once a day, and only what changed."))
            ToggleRow(tr("Only on Wi-Fi"), tr("Also counts for folder backup."), shared.wifiOnly, { v -> shared = shared.copy(wifiOnly = v); CameraBackup.save(context, CameraBackup.settings(context).copy(wifiOnly = v)) })
            ToggleRow(tr("Only while charging"), tr("Also counts for folder backup."), shared.charging, { v -> shared = shared.copy(charging = v); CameraBackup.save(context, CameraBackup.settings(context).copy(charging = v)) })
        }
        GlassPanel { ThingRow(tr("What's kept"), { Well(R.drawable.ic_my_data) }, { Note(book.on.filter { it in kinds }.joinToString(", ") { it.title }.ifEmpty { tr("Nothing") }) }, { go(Destination.SwitchData) }) ; GlassDivider(); KeptRow(book) { open(Inner.ACCOUNT) } }
        GlassPanel { EmergencyRow { open(Inner.EMERGENCY) } }
        GlassPanel { ThingRow(tr("Delete this phone's copies"), { Well(R.drawable.ic_trash) }, { Note(tr("From your cloud, and turns Switch off here. Photos and folders in Cloud stay.")) }, { deleting = true }) }
    }
    if (deleting) GlassDialog({ deleting = false }, tr("Delete this phone's copies?"), actions = {
        ButtonRow {
            GlassButton(tr("Keep them"), { deleting = false }, Modifier.weight(1f))
            GlassButton(tr("Delete for good"), {
                deleting = false
                val id = book.id
                scope.launch {
                    val left = CloudAccounts.all(context).filter { a -> Cloud.of(context, a).knownIndex()?.let { PhoneSets.of(it, id) } != null }
                        .filter { a -> runCatching { PhoneSets.drop(engine(context, a) ?: error(""), id); Cloud.of(context, a).changed() }.isFailure }
                    if (left.isEmpty()) { SwitchBook.forget(context); CameraBackup.schedule(context); toast.show(tr("This phone's copies are deleted")) }
                    else toast.show(tr("Couldn't delete all of them. Check the internet and try again."), error = true)
                }
            }, Modifier.weight(1f), kind = ButtonKind.Danger)
        }
    }) {
        kinds.forEach { kind -> book.kinds[kind]?.let { ThingRow(kind.title, { Well(kind.icon) }) { QeftoText(count(it.count), Modifier.padding(end = QeftoSpace.xs), style = Qefto.type.label, color = QeftoColors.Muted) } } }
        Note(tr("After that nobody can bring this phone back. Photos and folders in Cloud stay."))
    }
}
