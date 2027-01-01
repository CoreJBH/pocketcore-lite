package com.corejbh.pocketcorelite.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.corejbh.pocketcorelite.core.LiteController
import com.corejbh.pocketcorelite.core.LiteSettings
import com.corejbh.pocketcorelite.node.LiteNode
import com.corejbh.pocketcorelite.place.ArchivePlaceActivity
import com.corejbh.pocketcorelite.place.ArchivePlaces

/**
 * Four destinations: the node dashboard, the sync tools, the chain explorer and
 * the settings. The debug log lives inside SETTINGS so the tab bar stays clean.
 */
private val tabs = listOf("NODE", "SYNC", "EXPLORE", "SETTINGS")

@Composable
fun PocketCoreLiteApp() {
    val state by LiteNode.state.collectAsStateWithLifecycle()
    val archive by LiteController.state.collectAsStateWithLifecycle()
    val settings by LiteSettings.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Plain mutableStateOf: rememberSaveable can only store Bundle-compatible
    // values, and a MutableIntState is not one of them.
    var tab by rememberSaveable { mutableStateOf(0) }
    val actions = LiteNode.actions

    LaunchedEffect(state.message) {
        state.message?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            actions.consumeMessage()
        }
    }

    LaunchedEffect(archive.message) {
        archive.message?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            LiteController.consumeMessage()
        }
    }

    Scaffold(
        // The top of the theme's backdrop, not the tab bar's dark: the gradient
        // starts on the first pixel under the status bar, so the light theme has
        // no dark strip above its room.
        containerColor = PocketColors.BackdropTop,
        // The activity draws edge to edge, so the Scaffold itself has to keep the
        // status bar, the display cutout and the system navigation bar clear of
        // app UI. The bottom bar takes care of its own navigation bar inset.
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = { BottomBar(tab) { tab = it } }
    ) { padding ->
        // One backdrop for all four tabs: deep space with the emerald aura falling
        // from the top of the window, so a tab change does not change the room.
        AuraBackdrop(Modifier.padding(padding)) {
            when (tab) {
                0 -> NodeScreen(
                    state = state,
                    onStart = { force ->
                        if (state.config.archives && !ArchivePlaces.hasPlace) {
                            // Without a place nothing could leave the phone, and it would fill up.
                            Toast.makeText(context, "Choose where the archive goes, then press START.", Toast.LENGTH_LONG).show()
                            context.startActivity(Intent(context, ArchivePlaceActivity::class.java))
                        } else {
                            actions.start(force)
                        }
                    },
                    onStop = { actions.stop() }
                )
                1 -> SyncScreen(
                    state = state,
                    archive = archive,
                    onBuildArchive = { LiteController.buildArchive() },
                    onPruneArchive = { LiteController.pruneArchive() },
                    onVerifyArchive = { LiteController.verifyAll() }
                )
                2 -> ExploreScreen(
                    state = state,
                    archive = archive,
                    onVerifyArchive = { LiteController.verifyAll() },
                    onOpenSettings = { tab = 3 }
                )
                else -> SettingsScreen(
                    state = state,
                    settings = settings,
                    archive = archive,
                    onChange = { change -> actions.changeSettings(change) },
                    onScreenPrivacyChange = { enabled -> LiteSettings.setScreenPrivacy(enabled) },
                    onThemeChange = { theme -> LiteSettings.setTheme(theme) },
                    onRebuildAsFull = { actions.rebuildAsFull() },
                    onWipeData = { actions.wipeData() },
                    onBuildArchive = { LiteController.buildArchive() },
                    onPruneArchive = { LiteController.pruneArchive() }
                )
            }
        }
    }
}

@Composable
private fun BottomBar(selected: Int, onSelect: (Int) -> Unit) {
    // WindowInsets.safeDrawing covers a three-button navigation bar at the bottom
    // (portrait) and on the side (landscape), the gesture handle and the display
    // cutout. The padding sits inside the bar's black background, so the tabs stay
    // above the system buttons while the black canvas still runs behind them.
    val insets = WindowInsets.safeDrawing.only(
        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
    )
    Column(
        Modifier
            .fillMaxWidth()
            .background(PocketColors.Background)
            .windowInsetsPadding(insets)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(PocketColors.Hairline)
        )
        Row(
            Modifier
                .fillMaxWidth()
                .background(PocketColors.Background)
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEachIndexed { index, label ->
                val active = index == selected
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelect(index) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = label,
                        color = if (active) PocketColors.Text else PocketColors.Faint,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        letterSpacing = 1.sp
                    )
                    Box(
                        Modifier
                            .padding(top = 6.dp)
                            .height(2.dp)
                            .fillMaxWidth(if (active) 0.45f else 0f)
                            .background(if (active) PocketColors.Accent else Color.Transparent)
                    )
                }
            }
        }
    }
}
