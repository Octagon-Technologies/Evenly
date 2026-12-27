package app.splitevenly.ui.screen.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvField
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvToggle
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.imeAndDoneBarPadding
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.launch

/**
 * 3 · First-launch onboarding carousel (design/src/screens-auth.jsx).
 *
 * Notifications are deliberately not asked here: people refuse them before they have a reason to say yes,
 * and a refusal spends the OS's only prompt. The ask follows the first saved expense (`AfterSaveAskHost`).
 */
@Composable
fun OnboardingScreen(
    initialName: String = "",
    initialCurrency: String = "USD",
    onFinish: (name: String, baseCurrency: String) -> Unit = { _, _ -> },
    // Analytics stays out of this DI-free screen; the Route wrapper captures these against the same
    // step ids this list defines, so a reorder or insertion here needs no separate analytics-side edit.
    onStepViewed: (step: String) -> Unit = {},
    onStepCompleted: (step: String) -> Unit = {},
) {
    val c = EvenlyTheme.colors
    val steps = listOf("name", "analytics")
    var step by remember { mutableStateOf(0) }
    var name by remember { mutableStateOf(initialName) }
    var analytics by remember { mutableStateOf(true) }
    val cur = steps[step]

    LaunchedEffect(cur) { onStepViewed(cur) }

    fun advance() {
        onStepCompleted(cur)
        if (step < steps.lastIndex) step++ else onFinish(name, initialCurrency)
    }

    fun next() = advance()

    fun back() {
        if (step > 0) step--
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(c.page)
            .systemBarsPadding()
            // Continue rides above the keyboard, so the name step never needs the keyboard dismissed first.
            .imeAndDoneBarPadding()
            .padding(horizontal = 24.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (step > 0) {
                EvIconButton(EvIcons.Back, { back() }, modifier = Modifier.padding(end = 4.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                steps.indices.forEach { i ->
                    Box(
                        Modifier
                            .width(
                                if (i ==
                                    step
                                ) {
                                    22.dp
                                } else {
                                    7.dp
                                },
                            ).height(7.dp)
                            .clip(CircleShape)
                            .background(if (i == step) c.blue else c.borderStrong),
                    )
                }
            }
        }

        OnbBody(
            modifier = Modifier.weight(1f),
            icon =
                when (cur) {
                    "name" -> EvIcons.User
                    else -> EvIcons.Chart
                },
            title =
                when (cur) {
                    "name" -> "What should we call you?"
                    else -> "Help improve Evenly"
                },
            text =
                when (cur) {
                    "name" -> "This is how friends see you in groups."
                    else -> "Share anonymous usage data. No expense details, ever."
                },
        ) {
            when (cur) {
                "name" -> {
                    EvField("Display name") { EvTextField(name, { name = it }) }
                }

                else -> {
                    EvCard(padded = true) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Anonymous analytics", color = c.ink, fontWeight = FontWeight.SemiBold)
                                Text("On by default", color = c.ink2, fontSize = 13.5.sp)
                            }
                            EvToggle(analytics, { analytics = it })
                        }
                    }
                }
            }
        }

        EvButton("Continue", { next() }, modifier = Modifier.padding(bottom = 8.dp), leadingIcon = EvIcons.ChevR)
    }
}

@Composable
private fun OnbBody(
    icon: ImageVector,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val c = EvenlyTheme.colors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(c.blueTint), contentAlignment = Alignment.Center) {
                EvIcon(icon, size = 28.dp, tint = c.blueText)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.ink, letterSpacing = (-0.5).sp)
                Text(text, fontSize = 15.sp, color = c.ink2, lineHeight = 22.sp)
            }
        }
        content()
    }
}

@Preview
@Composable
private fun OnboardingPreview() {
    EvenlyTheme { OnboardingScreen() }
}
