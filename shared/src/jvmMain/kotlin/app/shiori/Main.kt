package app.shiori

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import app.shiori.ui.App

/** A phone-sized window, for working on the app without a phone. */
fun main() = application {
    Window(::exitApplication, WindowState(size = DpSize(412.dp, 892.dp)), title = "Shiori") { App() }
}
