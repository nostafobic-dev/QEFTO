package dev.nostafobic.qefto.phonecopy

import androidx.compose.runtime.Composable
import dev.nostafobic.qefto.Preferences
import dev.nostafobic.qefto.design.tr
import dev.nostafobic.qefto.ui.shell.Destination
import dev.nostafobic.qefto.ui.shell.LargeTitle
import dev.nostafobic.qefto.ui.shell.QeftoPage

@Composable
internal fun SwitchScreen(prefs: Preferences, page: Destination, go: (Destination) -> Unit) = QeftoPage { LargeTitle(page.label) }
