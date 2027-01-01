package com.corejbh.pocketcorelite.place

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.corejbh.pocketcorelite.core.LiteSettings
import com.corejbh.pocketcorelite.node.LiteNode
import com.corejbh.pocketcorelite.ui.AuraBackdrop
import com.corejbh.pocketcorelite.ui.PocketColors
import com.corejbh.pocketcorelite.ui.PocketCoreLiteTheme
import kotlinx.coroutines.launch

/** Where the archive is kept. Opened from the archive card on SETTINGS. */
class ArchivePlaceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        LiteSettings.attach(this)
        LiteNode.attach(this)
        // The same switch as on the other screens, and on until it has been read.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        lifecycleScope.launch {
            LiteSettings.state.collect {
                if (it.screenPrivacy) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        setContent {
            PocketCoreLiteTheme {
                Box(Modifier.fillMaxSize().background(PocketColors.BackdropTop)) {
                    AuraBackdrop(Modifier.safeDrawingPadding()) {
                        ArchivePlaceScreen(onBack = ::finish)
                    }
                }
            }
        }
    }

    /** A disk may have been plugged in or pulled out while the app was away. */
    override fun onStart() {
        super.onStart()
        ArchivePlaces.refresh()
    }
}
