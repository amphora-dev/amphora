package app.amphora.sdk.internal.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.MotionEvent

/**
 * Debug-only broadcast entry running inside `:wine` so automated tests can inject
 * deterministic virtual gamepad and relative-mouse events without stealing focus
 * from [SessionActivity]. Not packaged in release builds.
 *
 * Examples:
 * ```
 * adb shell am broadcast -n app.amphora/app.amphora.sdk.internal.session.DebugInputReceiver \
 *     --es cmd gp_connect --ei id 9001 --es name "Amphora Testpad" --ez rumble true
 * adb shell am broadcast -n app.amphora/app.amphora.sdk.internal.session.DebugInputReceiver \
 *     --es cmd gp_state --ei id 9001 --ei buttons 1 --ei lx 16384 --ei ly 32767 --ei rt 25000
 * adb shell am broadcast -n app.amphora/app.amphora.sdk.internal.session.DebugInputReceiver \
 *     --es cmd gp_disconnect --ei id 9001
 * adb shell am broadcast -n app.amphora/app.amphora.sdk.internal.session.DebugInputReceiver \
 *     --es cmd mouse_rel --ei dx 42 --ei dy -17
 * ```
 */
internal class DebugInputReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd").orEmpty()
        val ok =
            when (cmd) {
                "gp_connect" -> {
                    val id = intent.getIntExtra("id", DEFAULT_ID)
                    val name = intent.getStringExtra("name") ?: "Amphora Testpad"
                    val rumble = intent.getBooleanExtra("rumble", true)
                    SessionHost.connectVirtualGamepad(id, name, rumble)
                }

                "gp_state" -> {
                    val id = intent.getIntExtra("id", DEFAULT_ID)
                    SessionHost.updateVirtualGamepad(
                        id = id,
                        buttons = intent.getIntExtra("buttons", 0),
                        lx = intent.getIntExtra("lx", 0),
                        ly = intent.getIntExtra("ly", 0),
                        rx = intent.getIntExtra("rx", 0),
                        ry = intent.getIntExtra("ry", 0),
                        lt = intent.getIntExtra("lt", 0),
                        rt = intent.getIntExtra("rt", 0),
                        hatX = intent.getIntExtra("hat_x", 0),
                        hatY = intent.getIntExtra("hat_y", 0),
                    )
                }

                "gp_disconnect" -> {
                    SessionHost.disconnectVirtualGamepad(intent.getIntExtra("id", DEFAULT_ID))
                    true
                }

                "mouse_rel" -> {
                    SessionHost.injectRelativeMouse(
                        dx = intent.getIntExtra("dx", 0),
                        dy = intent.getIntExtra("dy", 0),
                        buttons = intent.getIntExtra("buttons", 0),
                        action = intent.getIntExtra("action", MotionEvent.ACTION_MOVE),
                        vscroll = intent.getIntExtra("vscroll", 0),
                    )
                }

                else -> false
            }
        Log.i(TAG, "cmd=$cmd ok=$ok")
    }

    private companion object {
        const val TAG = "AmphoraInput"
        const val DEFAULT_ID = 9001
    }
}
