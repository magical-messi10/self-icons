package app.quietrelay.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    private val relay get() = (application as QuietRelayApp).relay

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { QuietRelayUi(relay, ::openListenerSettings, ::openAppDetails) }
    }

    override fun onResume() {
        super.onResume()
        relay.checkListener()
    }

    private fun openListenerSettings(): Boolean {
        val direct = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, relay.component.flattenToString())
        return tryOpen(direct) || tryOpen(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) || openAppDetails()
    }

    private fun openAppDetails(): Boolean = tryOpen(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + packageName))
    )

    private fun tryOpen(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
