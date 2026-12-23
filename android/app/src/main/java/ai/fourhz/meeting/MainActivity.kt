package ai.fourhz.meeting

import ai.fourhz.meeting.ui.AppRoot
import ai.fourhz.meeting.ui.MeetingTheme
import ai.fourhz.meeting.i18n.Locales
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Locales.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Locales.refresh(this)
        enableEdgeToEdge()
        val app = application as MeetingApp
        setContent { MeetingTheme { AppRoot(app) } }
    }
}
