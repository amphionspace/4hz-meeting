package ai.fourhz.meeting

import ai.fourhz.meeting.ui.AppRoot
import ai.fourhz.meeting.ui.MeetingTheme
import ai.fourhz.meeting.i18n.Locales
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.mutableIntStateOf
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    private val offerReturns = mutableIntStateOf(0)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.dataString == "fourhzmeeting://offer") offerReturns.intValue++
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Locales.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Locales.refresh(this)
        enableEdgeToEdge()
        val app = application as MeetingApp
        if (intent.dataString == "fourhzmeeting://offer") offerReturns.intValue++
        setContent { MeetingTheme { AppRoot(app, offerReturns.intValue) } }
    }
}
