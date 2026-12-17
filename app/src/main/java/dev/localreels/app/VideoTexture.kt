package dev.localreels.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.Surface
import android.view.TextureView
import dev.jdtech.mpv.MPVLib

/** Each page owns its descriptor until mpv stops reading it. All JNI calls are serialized. */
// Created only by AndroidView with a descriptor and callbacks. XML inflation cannot supply them.
@android.annotation.SuppressLint("ViewConstructor")
internal class VideoTexture(
    context: Context,
    private val uri: Uri,
    private val platform: Boolean,
    private val photo: Boolean,
    private val startSeconds: Double,
    private val onPrimed: (Long) -> Unit,
    private val onAspect: (Float) -> Unit,
    private val onFrame: () -> Unit,
    private val onError: (String) -> Unit,
    private val onProgress: (Double, Double) -> Unit,
    private val preview: (() -> ParcelFileDescriptor)? = null,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private val thread = HandlerThread("LocalReels playback").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var mp4: Mp4Player? = null
    private var engine: MPVLib? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var surface: Surface? = null
    private var ownedTexture: SurfaceTexture? = null
    private var playing = false
    private var rate = 1.0
    @Volatile private var closed = false
    private var rendered = false
    private var restarted = false
    private var reported = false
    private var platformReady = false
    private val observer = object : MPVLib.EventObserver {
        override fun event(eventId: Int) {
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> worker.post {
                    val aspect = engine?.getPropertyDouble("video-out-params/aspect")
                    if (aspect != null && aspect.isFinite() && aspect > 0) {
                        main.post { if (!closed) onAspect(aspect.toFloat()) }
                    }
                }
                MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> main.post {
                    restarted = true
                    reportFrame()
                }
                MPVLib.MpvEvent.MPV_EVENT_END_FILE -> main.post {
                    if (!closed && (!photo || !rendered)) {
                        onError(if (photo) "This photo could not be decoded." else "The video stopped unexpectedly.")
                    }
                }
            }
        }
        override fun eventProperty(property: String) {}
        override fun eventProperty(property: String, value: Long) {}
        override fun eventProperty(property: String, value: Double) {}
        override fun eventProperty(property: String, value: Boolean) {}
        override fun eventProperty(property: String, value: String) {}
    }

    init {
        surfaceTextureListener = this
        isOpaque = true
    }

    /** TextureView normally allocates its surface on first draw. An adjacent page
     * can be composed but clipped for the entire time available to preload it. */
    fun prime() {
        if (!platform || closed || isAvailable) return
        val texture = SurfaceTexture(false)
        ownedTexture = texture
        setSurfaceTexture(texture)
        open(texture, 0, 0)
    }

    fun playback(enabled: Boolean, speed: Double) {
        if (closed || (playing == enabled && rate == speed)) return
        playing = enabled
        rate = speed
        worker.post {
            mp4?.playback(enabled, speed)
            engine?.setPropertyBoolean("pause", !enabled)
            engine?.setPropertyDouble("speed", speed)
        }
    }

    fun seek(seconds: Double) {
        if (!closed) worker.post {
            mp4?.seek(seconds)
            engine?.setPropertyDouble("time-pos", seconds)
        }
    }

    fun skip(seconds: Int) {
        if (closed) return
        worker.post {
            fun jump(time: Double, duration: Double) {
                if (duration <= 0 || !duration.isFinite() || !time.isFinite()) return
                val target = (time + seconds).coerceIn(0.0, (duration - 0.08).coerceAtLeast(0.0))
                mp4?.seek(target)
                engine?.setPropertyDouble("time-pos", target)
                main.post { if (!closed) onProgress(target, duration) }
            }
            mp4?.progress(::jump)
            val mpv = engine ?: return@post
            jump(mpv.getPropertyDouble("time-pos") ?: return@post,
                mpv.getPropertyDouble("duration") ?: return@post)
        }
    }

    fun progress() {
        if (!closed) worker.post {
            mp4?.progress { time, duration ->
                main.post { if (!closed) onProgress(time, duration) }
            }
            val mpv = engine ?: return@post
            val time = mpv.getPropertyDouble("time-pos") ?: return@post
            val duration = mpv.getPropertyDouble("duration") ?: return@post
            main.post { if (!closed) onProgress(time, duration) }
        }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (!platform) open(texture, width, height)
    }

    private fun open(texture: SurfaceTexture, width: Int, height: Int) {
        if (closed) return
        val paused = !playing
        val speed = rate
        worker.post {
            try {
                if (closed) return@post
                if (platform) {
                    val output = Surface(texture)
                    surface = output
                    val player = Mp4Player(android.media.MediaPlayer(), { time ->
                        main.post {
                            if (!closed) {
                                platformReady = true
                                onPrimed(time)
                                reportFrame()
                            }
                        }
                    }, {
                        main.post {
                            platformReady = true
                            reportFrame()
                        }
                    }, { aspect ->
                        main.post { if (!closed) onAspect(aspect) }
                    }, {
                        main.post { if (!closed) onError("Android could not decode this MP4.") }
                    })
                    mp4 = player
                    player.playback(!paused, speed)
                    player.prepare(context.applicationContext, uri, output, startSeconds)
                    return@post
                }
                val fd = preview?.invoke() ?: context.contentResolver.openFileDescriptor(uri, "r")
                    ?: error("The provider could not open this file.")
                descriptor = fd
                val mpv = MPVLib.create(context.applicationContext) ?: error("Could not initialize libmpv.")
                engine = mpv
                mpv.setOptionString("config", "no")
                if (preview != null) {
                    mpv.setOptionString("load-unsafe-playlists", "no")
                    mpv.setOptionString("access-references", "no")
                    mpv.setOptionString("cache-on-disk", "no")
                    mpv.setOptionString("demuxer-lavf-o", "protocol_whitelist=fd,pipe")
                }
                mpv.setOptionString("profile", "fast")
                mpv.setOptionString("msg-level", "all=warn")
                mpv.setOptionString("vd-lavc-threads", "2")
                mpv.setOptionString("osd-level", "0")
                mpv.setOptionString("sub-auto", "no")
                mpv.setOptionString("audio-file-auto", "no")
                mpv.setOptionString("vo", "gpu")
                mpv.setOptionString("gpu-context", "android")
                mpv.setOptionString("opengl-es", "yes")
                mpv.setOptionString("hwdec", "mediacodec-copy")
                mpv.setOptionString("ao", "audiotrack")
                mpv.setOptionString("loop-file", if (photo) "no" else "inf")
                if (photo) mpv.setOptionString("keep-open", "always")
                mpv.setOptionString("pause", if (paused) "yes" else "no")
                mpv.setOptionString("image-display-duration", "inf")
                mpv.setOptionString("demuxer-max-bytes", "4MiB")
                mpv.setOptionString("audio-display", "no")
                if (!photo && startSeconds > 0) mpv.setOptionString("start", startSeconds.toString())
                mpv.init()
                surface = Surface(texture).also(mpv::attachSurface)
                mpv.setPropertyString("android-surface-size", "${width}x$height")
                mpv.setPropertyDouble("speed", speed)
                mpv.addObserver(observer)
                mpv.command(arrayOf("loadfile", "fd://${fd.fd}"))
            } catch (failure: Exception) {
                main.post { if (!closed) onError(failure.localizedMessage ?: "Could not open media.") }
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        if (!closed) worker.post { engine?.setPropertyString("android-surface-size", "${width}x$height") }
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        rendered = true
        reportFrame()
    }

    private fun reportFrame() {
        if (!closed && !reported && rendered && (platformReady || restarted)) {
            reported = true
            onFrame()
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (ownedTexture == null && !closed) ownedTexture = texture
        close()
        return false
    }

    fun close() {
        if (closed) return
        closed = true
        val texture = ownedTexture ?: surfaceTexture
        worker.post {
            mp4?.release()
            mp4 = null
            engine?.removeObserver(observer)
            engine?.destroy()
            engine = null
            surface?.release()
            descriptor?.close()
            texture?.release()
            thread.quitSafely()
        }
    }
}
