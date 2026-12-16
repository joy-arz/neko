package dev.localreels.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

@Composable
internal fun PlaybackFocus(playing: Boolean, pause: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val onLoss by rememberUpdatedState(pause)
    DisposableEffect(context, playing) {
        if (!playing) return@DisposableEffect onDispose {}
        val audio = context.getSystemService(AudioManager::class.java)
        var active = true
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { if (active && it < 0) onLoss() }.build()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (active && intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onLoss()
            }
        }
        ContextCompat.registerReceiver(context, receiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) onLoss()
        onDispose {
            active = false
            context.unregisterReceiver(receiver)
            audio.abandonAudioFocusRequest(request)
        }
    }
}
