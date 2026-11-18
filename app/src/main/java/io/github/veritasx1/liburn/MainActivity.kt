package io.github.veritasx1.liburn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import io.github.veritasx1.liburn.ui.LocalPalette
import io.github.veritasx1.liburn.ui.Palette
import io.github.veritasx1.liburn.ui.App

class MainActivity : ComponentActivity() {
    private lateinit var modell: BrennerModell

    private val usb = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val g = IntentCompat.getParcelableExtra(i, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> modell.suchen()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> modell.getrennt(g)
                BrennerModell.FREIGABE -> modell.freigabeErhalten(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Texte.laden(this)
        // Michelle 18.11.: the core's refusals (command and sense) go to logcat under „LiBurn“
        io.github.veritasx1.liburn.kern.Protokoll.ausgabe = { android.util.Log.w("LiBurn", it) }
        enableEdgeToEdge()
        modell = BrennerModell(applicationContext)
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(BrennerModell.FREIGABE)
        }
        ContextCompat.registerReceiver(this, usb, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent {
            val dunkel = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            WindowCompat.getInsetsController(window, window.decorView).run {
                isAppearanceLightStatusBars = !dunkel
                isAppearanceLightNavigationBars = !dunkel
            }
            CompositionLocalProvider(LocalPalette provides Palette(dunkel)) {
                App(modell) { an ->
                    // Erasing (later burning) keeps the screen on – the phone must not sleep in the middle of it
                    if (an) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
        modell.suchen()
        geteilt(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) modell.suchen()
        geteilt(intent)
    }

    /** Card 3134a49e: what was shared to LiBurn (one or several items); card 0c2021e9: an audio CD from LiDio. */
    private fun geteilt(i: Intent) {
        if (i.action == "io.github.veritasx1.liburn.AUDIO_CD") {
            val clip = i.clipData
            val uris = if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else emptyList()
            modell.audioUebernehmen(i.getStringExtra(Intent.EXTRA_TEXT) ?: "", uris)
            return
        }
        val uris = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, android.net.Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, android.net.Uri::class.java).orEmpty()
            else -> return
        }
        if (uris.isNotEmpty()) modell.teilen(uris)
    }

    override fun onResume() {
        super.onResume()
        modell.suchen()
    }

    override fun onDestroy() {
        unregisterReceiver(usb)
        modell.schliessen()
        super.onDestroy()
    }
}
