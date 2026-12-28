package dev.iwut.fortress.wlan

import android.app.Activity
import android.os.Build
import android.os.Bundle
import dev.iwut.fortress.FortressApp
import dev.iwut.fortress.security.StrongBoxVault

/**
 * Transparent no-animation launcher shortcut target that triggers campus WLAN login
 * in the background and finishes immediately.
 */
class WlanShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }

        val appContext = applicationContext
        val vault = (appContext as? FortressApp)?.vault ?: StrongBoxVault(appContext)
        WlanLoginRunner.launchConnect(appContext, vault, showToast = true)
        finish()
    }

    override fun finish() {
        super.finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
