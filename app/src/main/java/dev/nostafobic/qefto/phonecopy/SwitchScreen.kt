package dev.nostafobic.qefto.phonecopy

import android.Manifest
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.Preferences
import dev.nostafobic.qefto.R
import dev.nostafobic.qefto.cloud.CameraBackup
import dev.nostafobic.qefto.cloud.Cloud
import dev.nostafobic.qefto.design.PageSwitch
import dev.nostafobic.qefto.design.Qefto
import dev.nostafobic.qefto.design.QeftoColors
import dev.nostafobic.qefto.design.QeftoIcon
import dev.nostafobic.qefto.design.QeftoRadius
import dev.nostafobic.qefto.design.QeftoSpace
import dev.nostafobic.qefto.design.QeftoText
import dev.nostafobic.qefto.design.qeftoClickable
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.ui.shell.Destination
import dev.nostafobic.qefto.ui.shell.InnerPage
import kotlinx.coroutines.delay

/*
 * Switch (3.0.0, docs/v3): a copy of this phone, kept by itself, and brought back on the next one. Its four tabs and its
 * part of Settings. What it copies and how is in PhoneCopy.kt; what it says about the phone in Standing.kt.
 */

/** A page opened over one of Switch's tabs; its key, and "copies:<kind>" for a kind's older copies. */
internal object Inner { const val SETUP = "setup"; const val ACCOUNT = "account"; const val COPIES = "copies:"; const val CHECK = "check"; const val NEXT = "next:"
    /** "setup:<id>": the set that goes once the new one is complete. "offer:<id>": bringing that phone back. */
    const val SETUP_FOR = "setup:"; const val OFFER = "offer:"
    /** "emergency", or "emergency>" and the page it was opened from; opening one. */
    const val EMERGENCY = "emergency"; const val OPEN = "open-file"
    /** After a page that was opened from Home itself, which would otherwise go back to the checkup. */
    const val HOME = "<home"
    /** What a page opened from another of these goes back to. */
    fun before(page: String?): String? = if (page?.endsWith(HOME) == true) null else if (page?.startsWith(NEXT) == true) CHECK else if (page?.startsWith("$EMERGENCY>") == true) page.removePrefix("$EMERGENCY>") else null
}

@Composable
internal fun SwitchScreen(prefs: Preferences, page: Destination, go: (Destination) -> Unit) {
    val context = LocalContext.current
    val known by PhoneFacts.known.collectAsState()
    val book by remember { SwitchBook.state(context) }.collectAsState()
    val phones by OldPhones.known.collectAsState()
    val back by remember { RestoreBook.state(context) }.collectAsState()
    KeepLooking(context)
    var inner by rememberSaveable(page) { mutableStateOf<String?>(null) }
    BackHandler(inner != null) { inner = Inner.before(inner) }
    val open: (String) -> Unit = { inner = it }
    // On a phone that looks new the offer is Switch's first page, until it's answered.
    val fresh = remember { OldPhones.looksNew(context) }
    val offer = phones?.firstOrNull { fresh && !book.setUp && back.id.isEmpty() && it.id !in back.later }
    val clean: (String, Boolean) -> Unit = { id, drop -> RestoreBook.update(context) { it.copy(later = it.later + id) }; inner = if (drop) Inner.SETUP_FOR + id else Inner.SETUP }
    PageSwitch(inner, label = "Switch", forward = { from, to -> to != null && Inner.before(from) != to }) { over ->
        val leave = { inner = Inner.before(over) }
        when {
            over == null -> when (page) {
                Destination.SwitchData -> DataPage(known, book, go, open)
                Destination.SwitchSettings -> SwitchSettingsPage(book, go, open)
                Destination.SwitchApps -> AppsPage(known, book, open)
                Destination.SwitchRestore -> RestoreTab(phones, known, book, back, go, open)
                else -> when {
                    // A phone on its way back is Home until the person is done with it.
                    back.id.isNotEmpty() -> BringingPage(back, go) { RestoreBook.update(context) { it.copy(id = "", file = "") }; if (back.file.isNotEmpty()) EmergencyOpen.close(context, back.file) }
                    offer != null && known?.facts?.telegram == true -> OfferPage(offer, false, go, { drop -> clean(offer.id, drop) }, {}, later = { RestoreBook.update(context) { it.copy(later = it.later + offer.id) } })
                    else -> HomePage(known, book, go, open, waits = phones?.firstOrNull { !book.setUp && !it.newer }, clean = clean)
                }
            }
            else -> InnerPage {
                when {
                    over == Inner.SETUP -> SetupPage(known, book, go, leave)
                    over.startsWith(Inner.SETUP_FOR) -> SetupPage(known, book, go, leave, replaces = over.removePrefix(Inner.SETUP_FOR))
                    over == Inner.ACCOUNT -> AccountPage(book, go, leave)
                    over == Inner.CHECK -> CheckPage(known, book, go, open, leave)
                    over.startsWith(Inner.NEXT) -> Next.of(over.removePrefix(Inner.NEXT).removeSuffix(Inner.HOME))?.let { NextPage(it, known, book, { inner = Inner.EMERGENCY + ">" + over }, check = { if (CheckRun.last.value == null) CheckRun.start(context); inner = Inner.CHECK }, leave) }
                    over.startsWith(Inner.EMERGENCY) -> EmergencyPage(known, go, leave)
                    over == Inner.OPEN -> OpenPage(book, go, { inner = null; go(Destination.Switch) }, leave)
                    over.startsWith(Inner.COPIES) -> CopyKind.of(over.removePrefix(Inner.COPIES))?.let { CopiesPage(it, known, leave) }
                    over.startsWith(Inner.OFFER) -> phones?.firstOrNull { it.id == over.removePrefix(Inner.OFFER) }?.let { p -> OfferPage(p, book.setUp, go, { drop -> clean(p.id, drop) }, { inner = null; go(Destination.Switch) }, leave) }
                }
            }
        }
    }
}

/** Looks at the phone while Switch is on screen: as it opens, and a moment after the cloud, the folders or the copies change. */
@Composable
private fun KeepLooking(context: Context) {
    val book by remember { SwitchBook.state(context) }.collectAsState()
    val cloud = remember(book.account) { Cloud.of(context, SwitchBook.account(context, book)) }
    val version by cloud.version.collectAsState()
    val phase by cloud.phase.collectAsState()
    val status by CameraBackup.status.collectAsState()
    val round = dev.nostafobic.qefto.design.refreshRound()
    LaunchedEffect(version, phase, status.running, status.lastRun, book, round) {
        // Several files arriving one after another are one look.
        if (PhoneFacts.known.value != null) delay(600)
        PhoneFacts.look(context)
        EmergencyNotes.send(context)
        OldPhones.refresh(context)
    }
}

// ---- The rows every page here is made of -----------------------------------------------------------------------------------

/** An icon in a round well, 40 dp: what leads a row. */
@Composable
internal fun Well(@DrawableRes icon: Int) = Box(Modifier.size(40.dp).background(QeftoColors.Well, CircleShape), contentAlignment = Alignment.Center) {
    QeftoIcon(icon, null, size = 20.dp, tint = QeftoColors.White)
}

/** One row: [lead], a name with [under] below it, and [end]. With [onClick] the whole row opens something, and says so with a chevron. */
@Composable
internal fun ThingRow(name: String, lead: (@Composable () -> Unit)? = null, under: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null, /** Nothing in it yet: grey, and it leads nowhere. */ quiet: Boolean = false, end: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (quiet) Modifier.semantics(mergeDescendants = true) { disabled() } else Modifier).then(if (onClick == null || quiet) Modifier else Modifier.qeftoClickable(label = name, shape = RoundedCornerShape(QeftoRadius.chip), onClick = onClick)).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(QeftoSpace.m), verticalAlignment = Alignment.CenterVertically) {
        if (quiet) Box(Modifier.graphicsLayer { alpha = QUIET }) { lead?.invoke() } else lead?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(QeftoSpace.xxs)) {
            QeftoText(name, style = Qefto.type.headline, color = if (quiet) QeftoColors.Muted else QeftoColors.White)
            under?.invoke()
        }
        end?.invoke()
        if (onClick != null && !quiet) QeftoIcon(R.drawable.ic_chevron, null, size = 18.dp, tint = QeftoColors.Muted)
    }
}
private const val QUIET = 0.55f

/** Starts a copy and says what happens now: an action nobody sees the effect of looks broken. */
internal fun copyNow(context: Context, toast: dev.nostafobic.qefto.design.ToastState) =
    toast.show(if (PhoneCopy.now(context)) tr("Copying what's new on this phone") else tr("It starts as soon as there's Wi-Fi"))

/** What Android asks before a kind can be read. */
internal fun permission(kind: CopyKind): String? = when (kind) { CopyKind.Contacts -> Manifest.permission.READ_CONTACTS; CopyKind.Calls -> Manifest.permission.READ_CALL_LOG; else -> null }

/** Asks Android for what [CopyKind]s need, all in one go of its own questions, then says which were allowed. */
@Composable
internal fun rememberAsk(done: (Set<CopyKind>) -> Unit): (Set<CopyKind>) -> Unit {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf("") }
    val told by rememberUpdatedState(done)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        told(asked.split(',').mapNotNull { CopyKind.of(it) }.filterTo(LinkedHashSet()) { k -> permission(k)?.let { granted(context, it) } ?: true })
    }
    return { kinds ->
        val need = kinds.mapNotNull { permission(it) }.filterNot { granted(context, it) }
        asked = kinds.joinToString(",") { it.key }
        if (need.isEmpty()) done(kinds) else ask.launch(need.toTypedArray())
    }
}
