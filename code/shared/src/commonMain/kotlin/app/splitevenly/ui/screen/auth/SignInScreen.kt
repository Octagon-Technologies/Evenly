package app.splitevenly.ui.screen.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.auth.OAuthProvider
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvOAuthButton
import app.splitevenly.ui.components.EvWordmark
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

@Composable
fun SignInScreen(
    onEmail: () -> Unit = {},
    onProvider: (OAuthProvider) -> Unit = {},
    onLegal: (String) -> Unit = {},
    error: String? = null,
) {
    val c = EvenlyTheme.colors
    Column(
        Modifier.fillMaxSize().background(c.page).systemBarsPadding().padding(horizontal = 24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            EvWordmark(size = 38.dp)
            Text(
                "Track shared expenses.\nPay through your own app.",
                color = c.ink2,
                fontSize = 19.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 28.sp,
                modifier = Modifier.widthIn(max = 280.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            EvOAuthButton("Continue with email", EvIcons.Mail, onEmail)
            EvOAuthButton("Continue with Google", EvIcons.GoogleColored, { onProvider(OAuthProvider.GOOGLE) }, iconTint = Color.Unspecified)
            val appleInk = if (c.isDark) Color.Black else Color.White
            Row(
                Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (c.isDark) Color.White else Color.Black)
                    .clickable(role = Role.Button) { onProvider(OAuthProvider.APPLE) },
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EvIcon(EvIcons.AppleMark, size = 20.dp, tint = appleInk)
                Text("Continue with Apple", color = appleInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            error?.let { Text(it, color = c.danger, fontSize = 14.5.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            ) {
                Text("Privacy", color = c.ink3, fontSize = 13.5.sp, modifier = Modifier.clickable { onLegal("privacy") })
                Text("·", color = c.ink3, fontSize = 13.5.sp)
                Text("Terms", color = c.ink3, fontSize = 13.5.sp, modifier = Modifier.clickable { onLegal("terms") })
            }
        }
    }
}

/** Also covers cold restore and provider redirects where there is no code field to keep on screen. */
@Composable
internal fun AccountProgressScreen(
    onRetry: (() -> Unit)? = null,
    onSignOut: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    Box(Modifier.fillMaxSize().background(c.page).systemBarsPadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (onRetry == null) {
                VerificationRing()
                Text("Checking your account", color = c.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            } else {
                Text("Couldn't load your profile", color = c.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Check your connection and try again.", color = c.ink2, textAlign = TextAlign.Center)
                EvButton("Try again", onRetry)
                EvButton("Sign out", onSignOut, variant = ButtonVariant.Text)
            }
        }
    }
}

@Preview
@Composable
private fun SignInPreview() {
    EvenlyTheme { SignInScreen() }
}
