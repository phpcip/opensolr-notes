package com.opensolr.notes.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity

/**
 * A whole screen's safe area: clear of the system's bars, of the camera and of the keyboard. The keyboard's room is given
 * at once where it is going to stand: following it as it slides would lay the whole screen out again at every frame, and
 * the keyboard itself would move in jerks, at the pace the screen can keep.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Modifier.screenRoom(): Modifier =
    windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.imeAnimationTarget))

/** How tall the keyboard is where it is going to stand, in pixels; 0 when it is leaving or gone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun keyboardHeight(): Int = WindowInsets.imeAnimationTarget.getBottom(LocalDensity.current)
