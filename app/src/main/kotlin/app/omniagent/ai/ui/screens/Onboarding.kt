package app.omniagent.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.omniagent.ai.ui.components.InfoCard

@Composable
fun OnboardingScreen(onFinish: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Spacer(Modifier.height(24.dp))
        Text("OmniAgent AI", style = MaterialTheme.typography.displaySmall)
        Text("One AI workspace. Your models. Your tools. Your projects.", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        InfoCard("Bring your own key", "The app has no AI of its own. Add a key from NVIDIA NIM, OpenRouter, OpenAI, Gemini, Anthropic or any compatible endpoint. Answers only appear once a provider really replies.")
        InfoCard("Your keys stay on this phone", "Keys are encrypted with the Android Keystore, hidden in the UI and sent only to the provider you chose. No analytics, no account.")
        InfoCard("An agent you control", "The agent plans, reads and edits files in a private project folder, and asks before anything that touches the outside world. Builds run remotely on GitHub, never on the phone.")
        Spacer(Modifier.height(8.dp))
        Button(onClick = onFinish, modifier = Modifier.fillMaxWidth()) { Text("Get started") }
        TextButton(onClick = onFinish, modifier = Modifier.fillMaxWidth()) { Text("Skip") }
    }
}
