package lt.strikkz.phevmonitor

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import lt.strikkz.phevmonitor.ui.AppRoot
import lt.strikkz.phevmonitor.ui.PhevTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as PhevApp
        setContent {
            PhevTheme {
                AppRoot(app.session, app.prefs, onKeepScreenOn = { on -> keepScreenOn(on) })
            }
        }
        keepScreenOn(app.prefs.keepScreenOn)
        Updater.check(this, force = false) // a new version shows up in Settings and as a dot on "Ещё"
    }

    private fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
