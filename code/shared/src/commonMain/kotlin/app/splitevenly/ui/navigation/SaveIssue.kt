package app.splitevenly.ui.navigation

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.domain.group.Group
import kotlinx.coroutines.flow.MutableStateFlow
import app.splitevenly.data.remote.supabase.RemoteGroupGateway
import app.splitevenly.data.remote.supabase.SyncEngine
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvModalScaffold
import app.splitevenly.ui.theme.EvenlyTheme
import org.koin.compose.getKoin
import kotlin.coroutines.cancellation.CancellationException

@Composable
internal fun SaveIssue(title: String, message: String, retry: (() -> Unit)? = null, dismiss: () -> Unit) {
    val c = EvenlyTheme.colors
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

/** Confirm again on tap. An earlier display check may predate rotation on another phone. */
@Composable
internal fun rememberInviteCheck(): suspend (GroupId, Boolean) -> String? {
    val koin = getKoin()
    var failed by remember { mutableStateOf(false) }
    if (failed) {
        SaveIssue("Couldn't verify this invite", "Check your connection and try sharing again.") { failed = false }
    }
    return { group, tapped ->
        val token = try {
            val gateway = koin.getOrNull<RemoteGroupGateway>()
            val user = koin.get<AuthSession>().currentUserId.value
            val confirmed = if (user != null) gateway?.currentInvite(group.value) else null
            if (tapped && confirmed == null && user != null && gateway != null) {
                koin.getOrNull<SyncEngine>()?.push(user.value)
                gateway.currentInvite(group.value)
            } else {
                confirmed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (tapped && token.isNullOrBlank()) failed = true
        token?.takeIf { it.isNotBlank() }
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
