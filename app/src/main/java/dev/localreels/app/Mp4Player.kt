package dev.localreels.app

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import java.io.IOException

/** Runs on the owning texture's playback thread, including MediaPlayer callbacks. */
internal class Mp4Player(
    private val player: MediaPlayer,
    private val onPrimed: (Long) -> Unit,
    private val onRendering: () -> Unit,
    private val onAspect: (Float) -> Unit,
    private val fallback: () -> Unit,
) {
    private var prepared = false
    private var released = false
    private var playing = false
    private var speed = 1f

    fun prepare(context: Context, uri: Uri, surface: Surface, start: Double) {
        player.setOnInfoListener { _, what, _ ->
            if (!released && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) onRendering()
            false
        }
        player.setOnErrorListener { _, _, _ ->
            if (!released) fallback()
            true
        }
        player.setOnVideoSizeChangedListener { _, width, height ->
            if (!released && width > 0 && height > 0) onAspect(width.toFloat() / height)
        }
        player.setOnPreparedListener {
            if (released) return@setOnPreparedListener
            if (it.videoWidth == 0 || it.videoHeight == 0) {
                fallback()
                return@setOnPreparedListener
            }
            prepared = true
            it.isLooping = true
            if (!playing) {
                it.setOnSeekCompleteListener { primed ->
                    if (!released) {
                        primed.setOnSeekCompleteListener(null)
                        onPrimed(android.os.SystemClock.uptimeMillis())
                    }
                }
            }
            if (!playing || start > 0) seek(start)
            if (playing) play()
        }
        player.setSurface(surface)
        context.contentResolver.openFileDescriptor(uri, "r")?.use {
            player.setDataSource(it.fileDescriptor)
        } ?: throw IOException("Cannot read the selected video.")
        player.prepareAsync()
    }

    private fun play() {
        player.start()
        if (player.playbackParams.speed != speed) {
            player.playbackParams = player.playbackParams.setSpeed(speed)
        }
    }

    fun playback(enabled: Boolean, rate: Double) {
        playing = enabled
        speed = rate.toFloat()
        if (prepared) {
            if (playing) play() else player.pause()
        }
    }

    fun seek(seconds: Double) {
        if (prepared) player.seekTo((seconds * 1000).toLong(), MediaPlayer.SEEK_CLOSEST)
    }

    fun progress(callback: (Double, Double) -> Unit) {
        if (prepared) callback(player.currentPosition / 1000.0, player.duration / 1000.0)
    }

    fun release() {
        released = true
        prepared = false
        player.release()
    }
}
