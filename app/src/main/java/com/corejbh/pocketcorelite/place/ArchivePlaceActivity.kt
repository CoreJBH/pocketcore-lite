package com.corejbh.pocketcorelite.place

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.corejbh.pocketcorelite.ui.PocketCoreLiteTheme

/**
 * Where the archive is kept. Open it from anywhere with
 * `startActivity(Intent(context, ArchivePlaceActivity::class.java))`, or put
 * [ArchivePlaceScreen] into a screen of your own.
 */
class ArchivePlaceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ArchivePlaces.attach(this)
        setContent {
            PocketCoreLiteTheme {
                ArchivePlaceScreen(onBack = ::finish)
            }
        }
    }

    /** A disk may have been plugged in or pulled out while the app was away. */
    override fun onStart() {
        super.onStart()
        ArchivePlaces.refresh()
    }
}
