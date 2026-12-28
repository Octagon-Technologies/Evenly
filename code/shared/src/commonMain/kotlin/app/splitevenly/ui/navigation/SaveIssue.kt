package app.splitevenly.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.remote.supabase.RemoteGroupGateway
import app.splitevenly.data.remote.supabase.SyncEngine
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.group.Group
import app.splitevenly.platform.ConnectivityObserver
import app.splitevenly.platform.NetworkStatus
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvModalScaffold
import app.splitevenly.ui.theme.EvenlyTheme
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/**
 * A failure the user must see before trying again.
 *
 * Routes call this next to the state it reports, which is above their screen, so siblings drawn later
 * would paint over it: the tap looks dead and the unseen dialog swallows the next Back press. The
 * zIndex keeps it on top wherever the call sits.
 */
@Composable
internal fun SaveIssue(title: String, message: String, retry: (() -> Unit)? = null, dismiss: () -> Unit) {
    val c = EvenlyTheme.colors
    Box(Modifier.zIndex(1f)) {
        EvModalScaffold(onDismiss = dismiss) {
            Text(title, color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(message, color = c.ink2, fontSize = 15.sp)
            Spacer(Modifier.height(20.dp))
            if (retry != null) {
                EvButton("Try again", retry)
                Spacer(Modifier.height(10.dp))
                EvButton("Go back", dismiss, variant = ButtonVariant.Dismiss)
            } else {
                EvButton("Got it", dismiss)
            }
        }
    }
}

internal sealed interface InviteCheck {
    data class Confirmed(val token: String) : InviteCheck

    data object Offline : InviteCheck

    data object Failed : InviteCheck
}

/**
 * Asks the server for a group's current invite. With [push], a group the server has not seen yet is
 * pushed and read again.
 *
 * Offline is answered before any call: the client retries a dead network for about seven seconds, long
 * enough for a tap on Share to look ignored.
 */
internal suspend fun confirmInvite(
    offline: suspend () -> Boolean,
    read: suspend () -> String?,
    push: (suspend () -> Unit)?,
): InviteCheck {
    if (offline()) return InviteCheck.Offline
    val token = try {
        read() ?: push?.let {
            it()
            read()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    return if (token.isNullOrBlank()) InviteCheck.Failed else InviteCheck.Confirmed(token)
}

private const val INVITE_RETRY_FIRST_MS = 1_000L
private const val INVITE_RETRY_MAX_MS = 15_000L

/**
 * Repeats a quiet [check] until the server confirms the invite. A new group opens before its first upload
 * finishes, and that upload changes nothing on the local row, so a single check would never be repeated.
 */
internal suspend fun awaitInvite(check: suspend () -> String?): String {
    var wait = INVITE_RETRY_FIRST_MS
    while (true) {
        check()?.let { return it }
        delay(wait)
        wait = (wait * 2).coerceAtMost(INVITE_RETRY_MAX_MS)
    }
}

/**
 * The invite token to show for a group, null until the server confirms it. Setting it back to null (a
 * failed tap on Share) starts the quiet checks again.
 */
@Composable
internal fun rememberShownInvite(
    group: Group?,
    userId: UserId?,
    check: suspend (GroupId, Boolean) -> String?,
): MutableState<String?> {
    val shown = remember(group?.id, group?.inviteToken, userId) { mutableStateOf<String?>(null) }
    LaunchedEffect(shown, shown.value == null) {
        if (userId != null && group != null && shown.value == null) shown.value = awaitInvite { check(group.id, false) }
    }
    return shown
}

/**
 * Confirm again on tap (the Boolean). An earlier display check may predate rotation on another phone.
 * Only a tap pushes local work or explains a failure; the display check stays quiet.
 */
@Composable
internal fun rememberInviteCheck(): suspend (GroupId, Boolean) -> String? {
    val koin = getKoin()
    val connectivity = koinInject<ConnectivityObserver>()
    var issue by remember { mutableStateOf<InviteCheck?>(null) }
    when (issue) {
        InviteCheck.Offline -> SaveIssue("You're offline", "Connect to the internet, then share the link again.") { issue = null }
        InviteCheck.Failed -> SaveIssue("Couldn't verify this invite", "Check your connection and try sharing again.") { issue = null }
        else -> Unit
    }
    return { group, tapped ->
        val gateway = koin.getOrNull<RemoteGroupGateway>()
        val user = koin.get<AuthSession>().currentUserId.value
        val result = confirmInvite(
            offline = { connectivity.status.first() == NetworkStatus.Offline },
            read = { if (user != null) gateway?.currentInvite(group.value) else null },
            push = if (tapped && user != null) ({ koin.getOrNull<SyncEngine>()?.push(user.value) }) else null,
        )
        if (tapped && result !is InviteCheck.Confirmed) issue = result
        (result as? InviteCheck.Confirmed)?.token
    }
}

/** Owned by one open creation sheet. A successful tap stays consumed until navigation. */
internal class GroupCreation {
    private val submitted = MutableStateFlow(false)

    suspend fun submit(create: suspend () -> AppResult<Group>): AppResult<Group>? {
        if (!submitted.compareAndSet(expect = false, update = true)) return null
        val result = try {
            create()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            AppResult.Err(AppError.Unexpected(e))
        }
        if (result is AppResult.Err) submitted.value = false
        return result
    }
}
