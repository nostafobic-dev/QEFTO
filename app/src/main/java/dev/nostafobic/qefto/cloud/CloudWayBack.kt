package dev.nostafobic.qefto.cloud

import android.os.Build
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi

/*
 * 3.0.0 (docs/v3/03-checkup.md, checks 1 and 2): could you get into this cloud without this phone? What Telegram says about
 * the account's other devices, and a try of the passphrase. Nothing here changes the account, and nothing of it is logged.
 */

/** [others]: devices besides this phone with Telegram open; [password], [email]: two-step password on, and an email to recover it; [days]: how long an unused account lives, 0 if unknown. */
@Immutable
data class WayBack(val others: Int, val password: Boolean, val email: Boolean, val days: Int)

/** One of an account's sessions, as far as it matters here. */
internal data class SessionFact(val device: String, val current: Boolean, val lastActive: Long)

/**
 * How many other devices can receive a sign-in code. Telegram's own app on this phone is a session of its own, but it's gone
 * with the phone, so sessions on a device of this model don't count (two phones of one model: better too careful). Nor do
 * those nobody has used for [IDLE_DAYS] days: an old tablet in a drawer may be signed out by the time it's needed.
 */
internal fun otherDevices(sessions: List<SessionFact>, model: String, now: Long): Int = sessions.count { s ->
    !s.current && !(model.isNotBlank() && s.device.contains(model.trim(), ignoreCase = true)) && now - s.lastActive < IDLE_DAYS * 86_400_000L
}

private const val IDLE_DAYS = 60L

/** Asks Telegram; null where it doesn't answer. */
suspend fun Cloud.wayBack(): WayBack? = try {
    withTimeoutOrNull(20_000) {
        val client = telegram ?: return@withTimeoutOrNull null
        val sessions = client.send(TdApi.GetActiveSessions()).sessions.map { SessionFact(it.deviceModel.orEmpty(), it.isCurrent, it.lastActiveDate * 1000L) }
        val password = client.send(TdApi.GetPasswordState())
        val days = runCatching { client.send(TdApi.GetAccountTtl()).days }.getOrDefault(0)
        WayBack(otherDevices(sessions, Build.MODEL.orEmpty(), System.currentTimeMillis()), password.hasPassword, password.hasRecoveryEmailAddress, days)
    }
} catch (e: CancellationException) { throw e } catch (_: Exception) { null }

/** The last two digits of the account's number, for the get-back page; empty if Telegram doesn't say. */
suspend fun Cloud.numberEnding(): String = try {
    withTimeoutOrNull(10_000) { telegram?.send(TdApi.GetMe())?.phoneNumber?.filter(Char::isDigit)?.takeLast(2) }.orEmpty()
} catch (e: CancellationException) { throw e } catch (_: Exception) { "" }

/** The keychain to try a passphrase on: the one in use, or the one this phone last opened the cloud with. */
private fun Cloud.triedOn(): Keychain? = keychain ?: secrets.text(Cloud.KEYCHAIN_SEEN)?.let { runCatching { Keychain.read(it) }.getOrNull() }

/** Whether an emergency file can be locked with this cloud's passphrase without asking for it: the cloud was opened on this phone. */
internal fun Cloud.canLock(): Boolean = secrets.plain(Cloud.MASTER) != null && secrets.plain(Cloud.KEYCHAIN_SEEN) != null

/** [key] locked as this cloud's own key is, so that its passphrase and its recovery key open it anywhere; null where that can't be. */
internal fun Cloud.emergencyLock(key: ByteArray): dev.nostafobic.qefto.phonecopy.EmergencyFile.Lock? {
    // The two are kept together each time the cloud opens, so they always belong to each other.
    val seen = secrets.text(Cloud.KEYCHAIN_SEEN)?.let { runCatching { Keychain.read(it) }.getOrNull() } ?: return null
    val master = secrets.get(Cloud.MASTER) ?: return null
    return try { dev.nostafobic.qefto.phonecopy.EmergencyFile.cloudLock(seen, master, key) } finally { master.fill(0) }
}

/** Changes with the passphrase, and tells nothing about it: the start of the hash of what's in the channel anyway. Empty when the cloud was never open here. */
internal fun Cloud.lockMark(): String = triedOn()?.let { CloudCrypto.sha256().digest(it.json().toByteArray()).take(6).joinToString("") { b -> "%02x".format(b) } }.orEmpty()

/** Whether [passphrase] opens this cloud; null where there's no key here to try it on. Only a try: nothing is opened, locked or remembered, and the letters are wiped. */
suspend fun Cloud.opensWith(passphrase: CharArray): Boolean? = withContext(Dispatchers.Default) {
    try { triedOn()?.let { key -> key.unlock(passphrase).fill(0); true } } catch (e: CancellationException) { throw e } catch (_: Exception) { false } finally { passphrase.fill(' ') }
}
