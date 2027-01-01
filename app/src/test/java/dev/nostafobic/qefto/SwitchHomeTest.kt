package dev.nostafobic.qefto

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import dev.nostafobic.qefto.design.GlassPanel
import dev.nostafobic.qefto.design.QeftoLooks
import dev.nostafobic.qefto.design.QeftoTheme
import dev.nostafobic.qefto.design.qeftoBackdrop
import dev.nostafobic.qefto.phonecopy.Mark
import dev.nostafobic.qefto.phonecopy.PhoneAround
import dev.nostafobic.qefto.phonecopy.PhoneFigure
import dev.nostafobic.qefto.phonecopy.PhonePose
import dev.nostafobic.qefto.phonecopy.Piece
import dev.nostafobic.qefto.phonecopy.PieceSays
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 3.0.0 (docs/v3/02-switch-home.md): the phone in Switch and its Home. Pictures: app/build/screenshots/switch-*.png. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class SwitchHomeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var look by mutableStateOf("jade")

    private fun shoot(name: String) {
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val whole = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { root.draw(android.graphics.Canvas(whole)) }
        val folder = File(System.getProperty("qefto.screenshots") ?: "build/screenshots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { whole.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val three = mapOf(Piece.Photos to PieceSays(1f, Mark.Safe, "8,214"), Piece.Contacts to PieceSays(1f, Mark.Safe, "318"), Piece.Calls to PieceSays(1f, Mark.Safe, "452"),
        Piece.Folders to PieceSays(0.8f, Mark.Not, "4 of 5"), Piece.Messages to PieceSays(0f, Mark.Out, "Left out"), Piece.Apps to PieceSays(0.95f, Mark.Not, "40 of 42"))

    @Test fun lookAtThePhone() {
        compose.setContent {
            QeftoTheme(look = QeftoLooks.of(look)) {
                Column(Modifier.fillMaxSize().qeftoBackdrop().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassPanel { PhoneAround(three, rim = { 0.6f }) }
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        PhoneFigure({ 1f }, pose = PhonePose.Copy, ghost = true)
                        PhoneFigure({ if (it.ordinal < 2) 1f else if (it == Piece.Calls) 0.5f else 0f }, pose = PhonePose.New, rim = { 1f }, up = Piece.Calls, lift = { 1f })
                    }
                }
            }
        }
        for (key in listOf("jade", "light", "cobalt", "murano")) { compose.runOnIdle { look = key }; shoot("switch-phone-$key") }
    }
}
