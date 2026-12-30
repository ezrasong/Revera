package com.music.spotui.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.myspoti.engine.R
import com.music.spotui.data.preferences.LiquidGlassPref
import com.music.spotui.data.preferences.LiteGlassPref
import com.music.spotui.ui.immersive.pages.ImmersiveSwitchRow
import com.music.spotui.ui.immersive.shell.LiquidGlassAvailability
import com.music.spotui.ui.immersive.shell.backdrop.BackdropSafeMode
import com.music.spotui.ui.immersive.shell.backdrop.LiteGlassMode
import com.music.spotui.ui.immersive.shell.liquidGlassAvailability

/** Single Liquid Glass switch row for Immersive Settings > Display (OFF = plain frosted blur). */
@Composable
internal fun ImmersiveLiquidGlassRow() {
    val ctx = LocalContext.current
    val glass = liquidGlassAvailability()
    val unsupported = glass == LiquidGlassAvailability.UNSUPPORTED
    ImmersiveSwitchRow(
        stringResource(R.string.settings_liquid_glass_title),
        checked = LiquidGlassPref.on && !unsupported,
        enabled = !unsupported,
        onChecked = { enable ->
            if (enable) {
                // Ensure a previously saved manual Lite Glass flag cannot silently lock the user out.
                BackdropSafeMode.resetFailures()
                LiteGlassPref.set(ctx, LiteGlassMode.OFF)
            }
            LiquidGlassPref.set(ctx, enable)
        },
        detail = stringResource(
            when {
                unsupported -> R.string.settings_liquid_glass_unsupported
                glass == LiquidGlassAvailability.REDUCED -> R.string.settings_liquid_glass_reduced
                else -> R.string.settings_liquid_glass_detail
            },
        ),
    )
}
