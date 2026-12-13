package com.corejbh.pocketcorelite.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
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

/**
 * Four destinations, the same four PocketCore has: the node, the sync tools, the
 * explorer and the settings. Lite adds its storage state inside them instead of
 * adding a fifth tab.
 */
private val tabs = listOf("NODE", "SYNC", "EXPLORE", "SETTINGS")

@Composable
fun PocketCoreLiteApp() {
    val state by LiteController.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(0) }

    LaunchedEffect(state.message) {
        state.message?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            LiteController.consumeMessage()
        }
    }

    Scaffold(
        containerColor = Lite.Backdrop,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = { BottomBar(tab) { tab = it } }
    ) { padding ->
        AuraBackdrop(Modifier.padding(padding)) {
            when (tab) {
                0 -> NodeScreen(
                    state = state,
                    onBuild = { LiteController.buildArchive() },
                    onPrune = { LiteController.pruneArchive() }
                )
                1 -> SyncScreen(
                    state = state,
                    onBuild = { LiteController.buildArchive() },
                    onVerify = { LiteController.verifyAll() }
                )
                2 -> ExploreScreen(
                    state = state,
                    onVerify = { LiteController.verifyAll() }
                )
                else -> SettingsScreen(
                    state = state,
                    onBuild = { LiteController.buildArchive() },
                    onPrune = { LiteController.pruneArchive() }
                )
            }
        }
    }
}

@Composable
private fun BottomBar(selected: Int, onSelect: (Int) -> Unit) {
    val insets = WindowInsets.safeDrawing.only(
        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
    )
    Column(
        Modifier
            .fillMaxWidth()
            .background(Lite.Backdrop)
            .windowInsetsPadding(insets)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Lite.Hairline)
        )
        Row(
            Modifier
                .fillMaxWidth()
                .background(Lite.Backdrop)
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
                        color = if (active) Lite.Text else Lite.Faint,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        letterSpacing = 1.sp
                    )
                    Box(
                        Modifier
                            .padding(top = 6.dp)
                            .height(2.dp)
                            .fillMaxWidth(if (active) 0.45f else 0f)
                            .background(if (active) Lite.Accent else Color.Transparent)
                    )
                }
            }
        }
    }
}
