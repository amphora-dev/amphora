package app.amphora.sdk.internal.session

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import app.amphora.sdk.internal.AmphoraLog

/**
 * An empty service in the `:wine` process. Bound while a launch is prepared so
 * the process is already up when [SessionActivity] starts; it loads nothing,
 * so the driver is still bound once per process, by the session.
 */
internal class SessionWarmup : Service() {
    override fun onBind(intent: Intent): IBinder = Binder()

    companion object {
        private var connection: ServiceConnection? = null

        fun bind(context: Context) {
            if (connection != null) return
            val app = context.applicationContext
            val conn =
                object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit

                    override fun onServiceDisconnected(name: ComponentName?) = Unit
                }
            try {
                if (app.bindService(Intent(app, SessionWarmup::class.java), conn, Context.BIND_AUTO_CREATE)) {
                    connection = conn
                } else {
                    app.unbindService(conn)
                }
            } catch (e: SecurityException) {
                AmphoraLog.w("cannot warm up the session process", e)
            }
        }

        fun unbind(context: Context) {
            val conn = connection ?: return
            connection = null
            try {
                context.applicationContext.unbindService(conn)
            } catch (e: IllegalArgumentException) {
                AmphoraLog.w("warm-up connection already gone", e)
            }
        }
    }
}
