package ai.fourhz.meeting

import ai.fourhz.meeting.ui.AppRoot
import ai.fourhz.meeting.ui.MeetingTheme
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as MeetingApp
        setContent { MeetingTheme { AppRoot(app) } }
    }
}
