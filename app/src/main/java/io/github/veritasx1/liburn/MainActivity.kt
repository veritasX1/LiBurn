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
import io.github.veritasx1.liburn.ui.Startseite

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
                Startseite(modell) { an ->
                    // Erasing (later burning) keeps the screen on – the phone must not sleep in the middle of it
                    if (an) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
        modell.suchen()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) modell.suchen()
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
