package app.splitevenly.ui.screen.bill

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.BannerVariant
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvBanner
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import kotlinx.coroutines.delay

/**
 * What the payer is looking at. The three states that matter are all reachable and all have a way out:
 * no link yet, a live link this device can draw, and a live link whose token lives on another device.
 */
data class ShareBillLinkState(
    val billTitle: String,
    /** `split-evenly.app/b/<token>`, or null until the route recovers the permanent token. */
    val url: String?,
    /** False while [url] is this device's own token and the server has not confirmed it yet. */
    val qrReady: Boolean = true,
    val exists: Boolean,
    val revoked: Boolean,
    val busy: Boolean = false,
    val itemCount: Int = 0,
    /** [url] is the group's invite link (a group bill): friends land on the web group page, not this bill alone. */
    val groupLink: Boolean = false,
) {
    val live: Boolean get() = exists && !revoked

    /** An even or by-amount bill (a quick split's usual case): friends see their share, there is nothing to pick. */
    val sharesOnly: Boolean get() = itemCount == 0
}

/**
 * "Let everyone claim" — the QR the payer holds up at the table (WEB_CLAIM_SPEC.md §3.9.3).
 *
 * **The QR is primary.** Holding up a screen beats messaging eleven people who are standing up to leave.
 * A group bill's QR and link are the group's invite link (owner's call, 2026-12-07, superseding §2.9's
 * "two different links"): friends open the web group page and pick the bill under "Needs your pick". A
 * one-time split has no group page, so it keeps its own per-bill `/s/` link that opens straight onto it.
 *
 * The link sits under the QR as text with a copy button, for anyone who isn't at the table to scan it.
 * DI-free.
 */
@Composable
fun BillShareLinkScreen(
    state: ShareBillLinkState,
    onBack: () -> Unit = {},
    onCreate: () -> Unit = {},
    onShare: () -> Unit = {},
    /** Share tapped before the link exists: the route says it is still being made rather than doing nothing. */
    onShareWhileCreating: () -> Unit = {},
    onCopyLink: () -> Unit = {},
    onRevoke: () -> Unit = {},
    onInviteToGroup: () -> Unit = {},
    onSeeProgress: () -> Unit = {},
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    var confirmRevoke by remember(state.url) { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(c.page)) {
        StatusBarScrim()
        EvTopBar(
            if (state.sharesOnly) "Share the split" else "Let friends pick their items",
            subtitle = if (state.itemCount > 0) "${state.billTitle} · ${plural(state.itemCount, "item")}" else state.billTitle,
            navIcon = { EvIconButton(EvIcons.Back, onBack) },
            showDivider = false,
        )
        notice?.let {
            Row(Modifier.fillMaxWidth().clickable { onDismissNotice() }) {
                EvBanner(it, variant = BannerVariant.Amber, leadingIcon = EvIcons.WifiOff)
            }
        }

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (state.sharesOnly) "Scan to see your share" else "Scan to pick your items",
                    color = c.ink,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    if (state.groupLink) {
                        "Friends open the group in their browser, tap their name, and pick from Needs your pick. No app or account needed."
                    } else {
                        "Friends open the bill in their browser and tap their name. No app or account needed."
                    },
                    color = c.ink2,
                    fontSize = 13.5.sp,
                )
            }

            val linkUsable = state.url != null && !state.revoked && state.live
            val qrShown = state.url != null && state.live && state.qrReady
            when {
                linkUsable || state.busy -> {
                    // The slot is reserved from the first frame and the QR animates into it, so nothing
                    // below it jumps. The link and Share never wait for the QR: they only need the URL.
                    QrSlot(if (qrShown) state.url else null)
                    if (state.url != null) {
                        LinkRow(state.url, onCopyLink)
                    } else {
                        QrLoadingCaption()
                    }
                }

                state.revoked -> {
                    DeadLinkNote("This link is off. Create a new QR to share this bill again.")
                }

                else -> {
                    DeadLinkNote("Couldn't load the QR. Try again when you're connected.")
                }
            }

            Spacer(Modifier.height(4.dp))

            // Every branch keeps a live primary action. A greyed-out control with no explanation is the
            // dead end AGENTS.md §7 forbids; creation starts automatically and this is the retry path.
            if (linkUsable) {
                EvButton("Share the link", onShare, leadingIcon = EvIcons.Share)
            } else if (state.busy) {
                EvButton("Share the link", onShareWhileCreating, leadingIcon = EvIcons.Share)
            } else {
                EvButton(
                    text = if (state.revoked || state.exists) "Create a new QR" else "Try again",
                    onClick = onCreate,
                    leadingIcon = EvIcons.Qr,
                )
            }

//            EvButton(
//                "Invite them to the group on Evenly",
//                onInviteToGroup,
//                variant = ButtonVariant.Text,
//                small = true,
//                enabled = !state.busy,
//            )

//            if (state.live) {
//                Spacer(Modifier.height(4.dp))
//                EvButton(
//                    if (confirmRevoke) "Tap again to turn it off" else "Turn the link off",
//                    onClick = { if (confirmRevoke) onRevoke() else confirmRevoke = true },
//                    variant = ButtonVariant.Danger,
//                    small = true,
//                    enabled = !state.busy,
//                )
//            }
//            Spacer(Modifier.height(24.dp))
        }
        // Claim progress is per item; a shares-only bill's "who has paid" lives on the bill itself.
        if (!state.sharesOnly) {
            Box(Modifier.fillMaxWidth().topHairline(c.border).padding(16.dp)) {
                EvButton("See claim progress", onSeeProgress, variant = ButtonVariant.Tonal)
            }
        }
    }
}

/**
 * The QR plate, or an empty slot of the same size in the page colour with a loading bar across its
 * middle. The QR fades and scales in once its URL is confirmed, so the layout under it never moves.
 */
@Composable
private fun QrSlot(url: String?) {
    val c = EvenlyTheme.colors
    Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
        AnimatedContent(
            targetState = url,
            transitionSpec = {
                (fadeIn(tween(320)) + scaleIn(tween(320), initialScale = 0.92f)) togetherWith fadeOut(tween(160))
            },
            contentAlignment = Alignment.Center,
            label = "qr-in",
        ) { ready ->
            if (ready != null) {
                // White plate + dark modules so it scans in both themes, and so a phone camera sees real contrast.
                Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(14.dp)) {
                    Image(
                        painter = rememberQrCodePainter(ready),
                        contentDescription = "QR code to claim this bill",
                        modifier = Modifier.size(QR_SIZE),
                    )
                }
            } else {
                Box(
                    Modifier.size(QR_SIZE + 28.dp).background(c.page),
                    contentAlignment = Alignment.Center,
                ) {
                    LinearProgressIndicator(
                        modifier = Modifier.width(120.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = c.blueText,
                        trackColor = c.border,
                    )
                }
            }
        }
    }
}

private val QR_SIZE = 208.dp

@Composable
private fun QrLoadingCaption() {
    val c = EvenlyTheme.colors
    Text(
        "Creating your link…",
        color = c.ink3,
        fontSize = 13.sp,
        modifier = Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun DeadLinkNote(body: String) {
    Note(icon = EvIcons.Info, title = "No one can claim right now", body = body)
}

@Composable
private fun Note(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
) {
    val c = EvenlyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        EvIcon(icon, size = 16.dp, tint = c.ink3, modifier = Modifier.padding(top = 2.dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(body, color = c.ink2, fontSize = 12.5.sp)
        }
    }
}

/** The link itself, readable and one tap to copy, for when a QR can't be scanned (texting someone not at the table). */
@Composable
private fun LinkRow(
    url: String,
    onCopy: () -> Unit,
) {
    val c = EvenlyTheme.colors
    var copied by remember(url) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(12.dp))
            .clickable {
                onCopy()
                copied = true
            }.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        EvIcon(EvIcons.Link, size = 16.dp, tint = c.ink3)
        Text(
            url.removePrefix("https://"),
            color = c.ink,
            fontSize = 13.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        EvButton(
            if (copied) "Copied" else "Copy",
            onClick = {
                onCopy()
                copied = true
            },
            variant = ButtonVariant.Secondary,
            small = true,
            fillMaxWidth = false,
        )
    }
}
