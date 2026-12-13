package com.music.spotui.ui.screens

import android.content.Intent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.PlaybackService
import com.music.spotui.cast.CastPlayback
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.NativeAudio
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmWebPlayback

@Composable
internal fun PlaybackDiagnostics(row: @Composable (open: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    row { open = true }
    if (!open) return

    val context = LocalContext.current
    var report by remember { mutableStateOf(playbackReport(context.packageName)) }
    val title = stringResource(R.string.playback_diagnostics)
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = { Text(report, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, title)
                    putExtra(Intent.EXTRA_TEXT, playbackReport(context.packageName))
                }
                context.startActivity(Intent.createChooser(send, null))
            }) { Text(stringResource(R.string.playback_diagnostics_export)) }
        },
        dismissButton = {
            TextButton(onClick = { report = playbackReport(context.packageName) }) {
                Text(stringResource(R.string.settings_update_refresh))
            }
        },
    )
}

private fun playbackReport(packageName: String): String = buildString {
    // The report is constructed from fixed labels and typed measurements. No raw log, track
    // metadata, exception, URL, extension identity, or account data enters the share intent.
    val spotify = MyspotiRuntime.takeIf { it.isStarted }
    val backend = when {
        CastPlayback.active -> "Cast"
        YtmWebPlayback.active -> "YouTube Music WebView"
        LocalPlayer.active.value -> "Local / extension audio"
        NativeAudio.holdsPlayback -> "Spotify native"
        spotify?.spotify?.player?.playsElsewhere?.value == true -> "Spotify Connect"
        spotify?.spotify?.player?.state?.value != null -> "Spotify WebView"
        else -> "Idle"
    }
    appendLine("Backend: $backend")
    appendLine("Buffering: ${SongPlayer.isBuffering}")
    spotify?.let {
        appendLine("Network: ${if (it.host.online.value) "online" else "offline"}")
        appendLine("Sign-in required: ${it.loginRequired.value}")
        it.spotify.player.playbackDiagnostics().forEach { (label, value) -> appendLine("$label: $value") }
    }
    appendLine("Media service: ${if (PlaybackService.isRunning) "running" else "stopped"}")
    val identity = when (packageName) {
        "com.apple.android.music" -> "Apple Music identity"
        "com.luna.music" -> "Luna Music identity"
        "com.spotify.music" -> "Spotify identity"
        else -> "Revera identity"
    }
    appendLine("OriginOS package: $identity")
    appendLine("OriginPlayer recognition: requires device verification")
}
