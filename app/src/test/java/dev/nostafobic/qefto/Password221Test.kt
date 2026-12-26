package dev.nostafobic.qefto

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.media3.common.MediaItem
import dev.nostafobic.qefto.watch.WatchActivity
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.net.ServerSocket
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread

/**
 * 2.2.1, the owner's recording: a browser broadcasts on this phone's hub with a password, the app watches it, the browser
 * changes the password, and the app went on playing. Here with the real hub, its real server and the real Watch page: the
 * page asks for the new one at once and says why, and what plays from the broadcast stops.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// The JDK's TLS on both sides, as in the tests of the hub's server.
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class Password221Test {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var hub: HubRuntime
    private lateinit var server: HubHttp
    private lateinit var laptop: HubPeer
    private var cast = ""
    @Volatile private var open = true
    private var screen: ActivityController<WatchActivity>? = null

    @Before fun start() {
        onDesktop()
        val port = ServerSocket(0).use { it.localPort }
        val root = CastServer.newKey(); val key = CastServer.newKey()
        val ca = HubTls.certificate(root, root, null, emptySet()); val leaf = HubTls.certificate(key, root, ca, setOf("127.0.0.1"))
        val store = KeyStore.getInstance("PKCS12").apply { load(null); setKeyEntry("hub", key.private, CharArray(0), arrayOf(leaf, ca)) }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }
        val ssl = SSLContext.getInstance("TLS", "SunJSSE").apply { init(keys.keyManagers, null, null) }
        hub = HubRuntime(RuntimeEnvironment.getApplication(), port = port)
        hub.tls = HubTls(ca, leaf, ssl)
        server = HubHttp("127.0.0.1", port, ssl, hub).also { it.start(3_000, true) }
        HubService.current.value = hub
        Sharing.hosting(HostRoom(hub.access, hub.library, hub.board, hub::castList, { hub.casts.ticket(hub.access.host, it) }, hub::castPicture))
        hub.access.pair("Laptop", hub.access.issue("pair").code, "192.168.1.40"); laptop = hub.access.peers().last { it.id != "host" }
        cast = page("page", "title" to "Laptop's videos", "password" to "beach",
            "files" to array(listOf("1914", "1900").map { obj("name" to "$it.mp4", "size" to 49_000, "mime" to "video/mp4", "modified" to 1) })).getString("id")
        // The page behind it: it keeps asking, as a browser's does.
        thread(isDaemon = true) { while (open) runCatching { hub.pageCasts.of(laptop, cast).ask(JSONObject()) }.onFailure { Thread.sleep(50) } }
    }
    @After fun stop() {
        open = false
        runCatching { screen?.pause()?.stop()?.destroy() }
        Sharing.hosting(null); Sharing.reset(); HubService.current.value = null
        server.stop(); hub.close()
    }

    /**
     * Robolectric has Android's classes but not its sockets, so the server mustn't peek at a connection Android's way here:
     * it takes the desktop's, as in the plain tests. A final field, so it goes through Unsafe.
     */
    private fun onDesktop() {
        val type = Class.forName("sun.misc.Unsafe"); val unsafe = type.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val field = HubHttp::class.java.getDeclaredField("ON_ANDROID"); val any = java.lang.reflect.Field::class.java
        val base = type.getMethod("staticFieldBase", any).invoke(unsafe, field); val at = type.getMethod("staticFieldOffset", any).invoke(unsafe, field)
        Class.forName(HubHttp::class.java.name, true, HubHttp::class.java.classLoader)
        type.getMethod("putBoolean", Any::class.java, Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).invoke(unsafe, base, at, false)
    }

    private fun page(op: String, vararg more: Pair<String, Any?>) = hub.pageCasts.action(laptop, obj("op" to op, "cast" to cast, *more))
    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun until(what: String, ms: Long = 12_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) { assertTrue(if (System.currentTimeMillis() < end) "" else "$what; on screen: ${words()}", System.currentTimeMillis() < end); Thread.sleep(20); shadowOf(android.os.Looper.getMainLooper()).idle(); compose.mainClock.advanceTimeBy(100) }
    }
    private fun words() = compose.onAllNodes(androidx.compose.ui.test.isRoot().not()).fetchSemanticsNodes()
        .flatMap { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text).orEmpty() }.joinToString(" | ") { it.text }
    private fun type(word: String) {
        // The one before may still be closing.
        until("one password sheet") { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
        compose.onNode(hasSetTextAction()).performTextInput(word)
        val go = hasText("Watch") and hasClickAction() and isEnabled()
        until("Watch can be tapped") { compose.onAllNodes(go).fetchSemanticsNodes().size == 1 }; compose.onNode(go).performClick()
    }
    private fun watching() = hub.pageCasts.hub(cast)!!.viewers().size

    /** The Watch page, opened and let in with the password it has now. */
    private fun watch() {
        val app = RuntimeEnvironment.getApplication()
        compose.mainClock.autoAdvance = false
        screen = Robolectric.buildActivity(WatchActivity::class.java, WatchActivity.intent(app, cast)).setup()
        until("it asks for the password") { shows("Laptop asks for a password.") }
        type("beach"); until("it's in") { watching() == 1 && shows("2 videos from Laptop") }
    }

    @Test fun `another password asks whoever is watching, at once`() {
        watch()
        val begun = System.currentTimeMillis(); page("pageLock", "password" to "hello")
        until("asked for the new one, with the reason") { shows("The password was changed. Type the new one to keep watching.") }
        assertTrue("at once: ${System.currentTimeMillis() - begun} ms", System.currentTimeMillis() - begun < 4_000)
        assertEquals(0, watching()); until("the videos are gone") { !shows("2 videos from Laptop") }
        type("beach"); until("the old one is of no use") { shows("That's not the password. 4 tries left.") }; assertEquals(0, watching())
        type("hello"); until("back in with the new one") { watching() == 1 && shows("2 videos from Laptop") }
        // Taken away: nobody is sent out.
        page("pageLock", "password" to ""); val until = System.currentTimeMillis() + 2_500
        until("time to notice") { System.currentTimeMillis() > until }; assertTrue(shows("2 videos from Laptop")); assertEquals(1, watching())
        // And one given to an open broadcast counts for whoever is in it too.
        page("pageLock", "password" to "door"); until("asked for it") { shows("This broadcast has a password now. Type it to keep watching.") }; assertEquals(0, watching())
    }

    @Test fun `what plays from it stops with it, and nothing else does`() {
        val app = RuntimeEnvironment.getApplication()
        // The real player behind the real link to it, as Android would connect them.
        val service = Robolectric.buildService(PlaybackService::class.java, Intent("androidx.media3.session.MediaSessionService")).create()
        val name = ComponentName(app, PlaybackService::class.java)
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.get().onBind(Intent("androidx.media3.session.MediaSessionService").setComponent(name)))
        val player = service.get().onGetSessionPlayer()
        try {
            watch()
            fun put(uri: String) { player.setMediaItem(MediaItem.Builder().setMediaId(uri).setUri(Uri.parse(uri)).build()); until("it's in the player") { PlaybackService.active.value } }
            put("${hub.here()!!.base}/api/b/$cast/file/1914")
            page("pageLock", "password" to "hello")
            until("asked for the new one") { shows("The password was changed. Type the new one to keep watching.") }
            until("and the player is empty") { player.mediaItemCount == 0 }
            // A song of one's own goes on, whatever happens to the broadcast.
            type("hello"); until("back in") { watching() == 1 }
            put("file:///music/song.mp3"); page("pageLock", "password" to "again")
            until("asked again") { shows("The password was changed. Type the new one to keep watching.") }
            val until = System.currentTimeMillis() + 1_500; until("time to stop it") { System.currentTimeMillis() > until }; assertEquals(1, player.mediaItemCount)
        } finally { runCatching { service.destroy() } }
    }

    private fun PlaybackService.onGetSessionPlayer() =
        (PlaybackService::class.java.getDeclaredField("session").apply { isAccessible = true }.get(this) as androidx.media3.session.MediaSession).player
}
