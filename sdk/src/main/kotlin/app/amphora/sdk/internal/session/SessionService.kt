package app.amphora.sdk.internal.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Process
import app.amphora.sdk.R
import app.amphora.sdk.internal.AmphoraLog
import app.amphora.sdk.internal.LocaleWrap

/**
 * Foreground service hosted in the `:wine` process for the lifetime of a
 * running session.
 *
 * Without a foreground service in `:wine`, Android freezes the session cgroup
 * ~10 seconds after the user switches apps and Android 15+ destroys the UID's
 * TCP sockets while frozen. Started via [Context.startService] (not
 * `startForegroundService`) while [SessionActivity] is in the foreground so
 * short-lived Wine programs that `_exit(0)` early never leave an unfulfilled
 * foreground-promotion promise.
 */
internal class SessionService : Service() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleWrap.wrap(newBase))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val spec = SessionHost.spec ?: return START_NOT_STICKY.also { leave() }
        if (intent?.action == ACTION_END) {
            SessionHost.end()
        } else {
            promote(spec.title)
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!SessionHost.active) {
            leave()
            return
        }
        // SessionActivity shares the host task when launched from the library (rootIntent is
        // MainActivity) or owns its own task when launched standalone (RunActivity). Either way,
        // dismissing the app card from recents ends the active session cleanly.
        SessionHost.end()
    }

    private fun promote(title: String) {
        ensureChannel()
        val notification = buildNotification(title)
        try {
            // Two-arg startForeground uses FOREGROUND_SERVICE_TYPE_MANIFEST (specialUse).
            startForeground(NOTIFICATION_ID, notification)
        } catch (e: IllegalStateException) {
            // Covers API 31+ ForegroundServiceStartNotAllowedException without raising minSdk.
            degrade(e)
        } catch (e: SecurityException) {
            degrade(e)
        }
    }

    private fun degrade(e: Exception) {
        AmphoraLog.w("could not promote session service to foreground; continuing without background protection", e)
        SessionHost.logWarning("foreground service promotion failed (${e.javaClass.simpleName}: ${e.message})")
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.amphora_notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.amphora_notif_channel_desc)
                setShowBadge(false)
            }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(title: String): Notification {
        val resumeIntent =
            SessionActivity.resumeIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val contentIntent =
            PendingIntent.getActivity(
                this,
                REQ_RESUME,
                resumeIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val endIntent =
            PendingIntent.getService(
                this,
                REQ_END,
                Intent(this, SessionService::class.java).setAction(ACTION_END),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val endAction = Notification.Action.Builder(
            null,
            getString(R.string.amphora_btn_end_session),
            endIntent,
        ).build()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.amphora_ic_session)
            .setContentTitle(title)
            .setContentText(getString(R.string.amphora_notif_session_running))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(contentIntent)
            .addAction(endAction)
            .build()
    }

    /** Restarted by the system with no active session; exit so `:wine` does not linger empty. */
    private fun leave() {
        stopSelf()
        Process.killProcess(Process.myPid())
    }

    companion object {
        private const val CHANNEL_ID = "amphora.session"
        private const val NOTIFICATION_ID = 1001
        private const val REQ_RESUME = 1
        private const val REQ_END = 2
        private const val ACTION_END = "app.amphora.sdk.session.END"

        fun start(context: Context) {
            try {
                context.startService(Intent(context, SessionService::class.java))
            } catch (e: IllegalStateException) {
                AmphoraLog.w("could not start session service", e)
                SessionHost.logWarning("foreground service start failed (${e.javaClass.simpleName}: ${e.message})")
            } catch (e: SecurityException) {
                AmphoraLog.w("could not start session service", e)
                SessionHost.logWarning("foreground service start failed (${e.javaClass.simpleName}: ${e.message})")
            }
        }

        /** Synchronous stopService() before finishAndRemoveTask()/killProcess() prevents AMS restart. */
        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, SessionService::class.java)) }
                .onFailure { AmphoraLog.w("could not stop session service", it) }
        }
    }
}
