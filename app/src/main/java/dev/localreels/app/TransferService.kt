package dev.localreels.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import dev.localreels.share.*
import kotlinx.coroutines.*

internal const val OPEN_TRANSFER = "dev.localreels.app.TRANSFER"
private const val CHANNEL = "nearby-transfer"
private const val ID = 761
private const val PAUSE = "pause"

internal fun Context.keepTransfer() {
    startForegroundService(Intent(this, TransferService::class.java))
}

class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as LocalReelsApplication
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var observer: Job? = null
    private lateinit var wake: PowerManager.WakeLock
    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Nearby transfers",
            NotificationManager.IMPORTANCE_LOW))
        wake = getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "neko:nearby")
        wake.acquire(6 * 60 * 60 * 1000L)
    }

    private fun notice(s: Status, finished: Boolean = false): Notification {
        val open = PendingIntent.getActivity(this, ID, Intent(this, MainActivity::class.java)
            .setAction(OPEN_TRANSFER).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pause = PendingIntent.getService(this, ID, Intent(this, TransferService::class.java)
            .setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)
        val transferring = s.stage == Stage.TRANSFER
        val label = when {
            finished -> "Nearby"
            !transferring -> "Waiting for the other device"
            s.percent == 100 -> "Verifying files"
            s.sending -> "Sending · ${s.percent}%"
            else -> "Receiving · ${s.percent}%"
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(if (s.sending) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_download)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
            .setContentIntent(open).setContentTitle(label).setOngoing(!finished).setAutoCancel(finished)
            .apply {
                if (finished) setContentText(s.message)
                else {
                    setProgress(100, s.percent, !transferring || s.percent == 100)
                    addAction(Notification.Action.Builder(null, if (transferring) "Pause" else "Cancel", pause).build())
                    if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                }
            }.build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nearby = app.nearby
        if (intent?.action == PAUSE) {
            if (nearby.protectedTransfer) nearby.decline()
            stopSelf()
            return START_NOT_STICKY
        }
        manager.cancel(ID + 1)
        startForeground(ID, notice(nearby.status.value))
        observer?.cancel()
        observer = scope.launch {
            nearby.status.collect { status ->
                if (!nearby.protectedTransfer) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    if (status.message.isNotEmpty() && manager.areNotificationsEnabled())
                        manager.notify(ID + 1, notice(status, true))
                    if (!app.nearbyVisible) nearby.leave()
                    stopSelf(startId)
                    cancel()
                } else {
                    if (manager.areNotificationsEnabled()) manager.notify(ID, notice(status))
                    delay(350)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        app.nearby.decline()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        if (wake.isHeld) wake.release()
        super.onDestroy()
    }
}
