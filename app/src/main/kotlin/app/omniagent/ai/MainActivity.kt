package app.omniagent.ai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import app.omniagent.ai.data.prefs.AppSettings
import app.omniagent.ai.ui.AppNav
import app.omniagent.ai.ui.screens.OnboardingScreen
import app.omniagent.ai.ui.theme.OmniTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val c = container
        setContent {
            val s by c.settings.settings.collectAsState(initial = null as AppSettings?)
            val scope = rememberCoroutineScope()
            OmniTheme(s?.theme ?: app.omniagent.ai.data.prefs.ThemeMode.DARK) {
                Surface(Modifier.fillMaxSize().systemBarsPadding().imePadding(), color = MaterialTheme.colorScheme.background) {
                    val cur = s
                    when {
                        cur == null -> {}
                        !cur.onboardingDone -> OnboardingScreen { scope.launch { c.settings.setOnboardingDone(true) } }
                        else -> AppNav()
                    }
                }
            }
        }
    }
}
