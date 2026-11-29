package com.example.evoke.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class NavTab { HOME, PROFILE, NONE }

// How long the bubble glides on its own before the (heavier) Profile screen is
// built. Raise it if the end of the glide still stutters, lower it if Profile
// feels slow to open.
private const val GLIDE_BEFORE_NAVIGATE_MS = 400L

@Composable
fun BottomNavBar(
    selectedTab    : NavTab     = NavTab.NONE,
    onHomeClick    : () -> Unit = {},
    onProfileClick : () -> Unit = {},
    modifier       : Modifier = Modifier
) {
    val models = listOf(
        MeowBottomNavigationModel(id = 1, icon = Icons.Default.Home),
        MeowBottomNavigationModel(id = 2, icon = Icons.Default.Person)
    )

    // The tab the bubble should show right now. It moves the instant the user taps,
    // BEFORE the route changes, so the glide starts on a light frame.
    var optimisticTab by remember { mutableStateOf<NavTab?>(null) }
    var navJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    // Once the route really changes, the real value takes over.
    LaunchedEffect(selectedTab) { optimisticTab = null }

    val shownTab = optimisticTab ?: selectedTab

    val selectedId = when (shownTab) {
        NavTab.HOME    ->  1
        NavTab.PROFILE ->  2
        NavTab.NONE    -> -1
    }

    MeowBottomNavigation(
        models        = models,
        selectedId    = selectedId,
        onTabSelected = { model ->
            if (model.id == 1) {
                navJob?.cancel()
                optimisticTab = null
                onHomeClick()
            } else if (selectedTab != NavTab.PROFILE) {
                // 1) start the bubble now  2) open Profile once the glide is done
                optimisticTab = NavTab.PROFILE
                navJob?.cancel()
                navJob = scope.launch {
                    delay(GLIDE_BEFORE_NAVIGATE_MS)
                    onProfileClick()
                }
            }
        },
        modifier      = modifier
    )
}

// BottomNavBar.kt

@Composable
fun rememberBottomNavBarHeight(): Dp {
    val navBarInset        = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val systemGestureInset = WindowInsets.systemGestures.asPaddingValues().calculateBottomPadding()
    val extraBottomPadding = if (systemGestureInset <= navBarInset) navBarInset * 0.4f else 0.dp
    return NAV_BAR_DESIGN_HEIGHT.dp + extraBottomPadding
}


@Composable
fun rememberBottomContentPadding(): Dp {
    return rememberBottomNavBarHeight() - (NAV_BAR_DESIGN_HEIGHT * NAV_BAR_TOP_FRACTION).dp
}