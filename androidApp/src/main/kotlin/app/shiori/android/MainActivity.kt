package app.shiori.android

import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.shiori.data.Links
import app.shiori.data.Reminders
import app.shiori.data.startWith
import app.shiori.ui.App

class ShioriApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startWith(this)
        Reminders.icon = R.drawable.ic_note
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(dark, dark)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) pass(intent)
        setContent { App() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pass(intent)
    }

    private fun pass(intent: Intent) {
        intent.getStringExtra(Reminders.TITLE)?.let { Links.titles.trySend(it) }
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let { Links.incoming.trySend(it) }
    }
}
