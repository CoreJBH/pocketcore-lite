package com.corejbh.pocketcorelite

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.corejbh.pocketcorelite.bitcoind.NodeController
import com.corejbh.pocketcorelite.core.LiteController
import com.corejbh.pocketcorelite.core.LiteSettings
import com.corejbh.pocketcorelite.node.LiteNode
import com.corejbh.pocketcorelite.place.ArchivePlaces
import com.corejbh.pocketcorelite.ui.PocketCoreLiteRoot
import com.corejbh.pocketcorelite.ui.PocketCoreLiteTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** A card that Android could not show before the permission is posted again. */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) NodeController.ensureServiceRunning()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        LiteSettings.attach(this)
        LiteController.attach(this)
        LiteNode.attach(this)
        // Before the first frame, and before the setting has been read: the flag is
        // on unless the stored choice says otherwise, as in PocketCore.
        applyScreenPrivacy(true)
        lifecycleScope.launch {
            LiteSettings.state.collect { settings -> applyScreenPrivacy(settings.screenPrivacy) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            PocketCoreLiteTheme {
                PocketCoreLiteRoot()
            }
        }
    }

    /** The card of a running node comes back when it was swiped away. */
    override fun onStart() {
        super.onStart()
        NodeController.ensureServiceRunning()
        ArchivePlaces.refresh()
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
