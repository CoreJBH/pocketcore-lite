package com.corejbh.pocketcorelite

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.corejbh.pocketcorelite.core.LiteController
import com.corejbh.pocketcorelite.ui.PocketCoreLiteApp
import com.corejbh.pocketcorelite.ui.PocketCoreLiteTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        LiteController.attach(this)
        setContent {
            PocketCoreLiteTheme {
                PocketCoreLiteApp()
            }
        }
    }
}
