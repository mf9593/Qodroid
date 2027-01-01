package com.pxkf.qodroid.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Height of the floating bottom navigation dock above the system gesture
 * inset (the 58dp dock surface plus 10dp top/bottom outer padding).
 */
val FloatingNavBarHeight = 78.dp

/**
 * Bottom space a pager page must keep clear so its last content is not hidden
 * behind the floating navigation dock + the system navigation-bar inset.
 */
@Composable
fun rememberFloatingNavBottomInset(): Dp {
    val density = LocalDensity.current
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)
    return FloatingNavBarHeight + with(density) { navBottomPx.toDp() }
}
