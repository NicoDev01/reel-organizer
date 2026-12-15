package de.reelorganizer.capture

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.SharedPreferences
import de.reelorganizer.capture.data.Projekte
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import de.reelorganizer.capture.data.AppDb
import de.reelorganizer.capture.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instanz = this
        db = AppDb.erstellen(this)
        prefs = getSharedPreferences("reel-inbox", MODE_PRIVATE)
        Projekte.laden()
        benachrichtigungsKanal()
        direktTeilenAnbieten()
    }

    private fun benachrichtigungsKanal() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val kanal = NotificationChannel(
            KANAL_FERTIG,
            "Fertige Analysen & Antworten",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Meldet, wenn der PC eine Reel-Analyse oder Projekt-Umsetzung abgeschlossen hat."
        }
        nm.createNotificationChannel(kanal)
    }

    /** Sharing-Shortcut: App erscheint in der ersten Reihe des Android-Teilen-Menüs. */
    private fun direktTeilenAnbieten() {
        val sc = ShortcutInfoCompat.Builder(this, "inbox")
            .setShortLabel(getString(R.string.app_name))
            .setLongLived(true)
            .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
            .setCategories(setOf("de.reelorganizer.capture.SHARE_TARGET"))
            .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW))
            .build()
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(this, sc) }
    }

    companion object {
        const val KANAL_FERTIG = "reel_fertig"
        lateinit var instanz: App
            private set
        lateinit var db: AppDb
            private set
        lateinit var prefs: SharedPreferences
            private set

        @Volatile
        var sichtbar: Boolean = false

        /** Für Schreibvorgänge, die das Schließen des Sheets überleben sollen. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
