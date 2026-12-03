package app.splitevenly.ui.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.platform.AnalyticsConsent
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvModalScaffold
import app.splitevenly.ui.theme.EvenlyTheme
import org.koin.compose.koinInject

/**
 * One-time analytics ask for opt-in regions (EU/EEA, Canada), shown over Home until the user answers.
 *
 * The two answers sit side by side at equal size: GDPR consent is invalid if refusing is harder than
 * accepting. A tap outside records nothing, so analytics stay off and the ask returns on the next launch.
 */
@Composable
fun AnalyticsConsentPrompt() {
    val consent = koinInject<AnalyticsConsent>()
    val state by consent.state.collectAsStateWithLifecycle()
    var dismissedThisLaunch by rememberSaveable { mutableStateOf(false) }
    if (!state.needsPrompt || dismissedThisLaunch) return

    val c = EvenlyTheme.colors
    EvModalScaffold(onDismiss = { dismissedThisLaunch = true }) {
        Text("Help improve Evenly?", color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Let us collect usage data, like which screens you open and where things go wrong. " +
                "You can change this anytime in Settings.",
            color = c.ink2,
            fontSize = 15.sp,
        )
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            EvButton(
                "Don't allow",
                { consent.set(false) },
                modifier = Modifier.weight(1f),
                variant = ButtonVariant.Secondary,
                fillMaxWidth = false,
            )
            EvButton(
                "Allow",
                { consent.set(true) },
                modifier = Modifier.weight(1f),
                variant = ButtonVariant.Secondary,
                fillMaxWidth = false,
            )
        }
    }
}
