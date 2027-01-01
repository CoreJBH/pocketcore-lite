package com.corejbh.pocketcorelite

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.corejbh.pocketcorelite.core.LiteController
import com.corejbh.pocketcorelite.core.LiteSettings
import com.corejbh.pocketcorelite.ui.PocketCoreLiteRoot
import com.corejbh.pocketcorelite.ui.PocketCoreLiteTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        LiteSettings.attach(this)
        LiteController.attach(this)
        // Before the first frame, and before the setting has been read: the flag is
        // on unless the stored choice says otherwise, as in PocketCore.
        applyScreenPrivacy(true)
        lifecycleScope.launch {
            LiteSettings.state.collect { settings -> applyScreenPrivacy(settings.screenPrivacy) }
        }
        setContent {
            PocketCoreLiteTheme {
                PocketCoreLiteRoot()
            }
        }
    }

    /** Keeps this window out of the recent-apps thumbnail and out of screenshots. */
    private fun applyScreenPrivacy(enabled: Boolean) {
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}
