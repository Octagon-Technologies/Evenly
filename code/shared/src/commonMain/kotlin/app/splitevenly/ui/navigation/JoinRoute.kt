package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.backhandler.BackHandler
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.data.claim.PlaceholderClaimCoordinator
import app.splitevenly.data.claim.joinNames
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.group.ClaimPreview
import app.splitevenly.domain.group.Group
import app.splitevenly.domain.group.InvitePreview
import app.splitevenly.domain.group.UnclaimedName
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.platform.AnalyticsEvents
import app.splitevenly.platform.EvAnalytics
import app.splitevenly.platform.PlaceholderClaimSources
import app.splitevenly.ui.screen.group.ClaimConfirmPersonUi
import app.splitevenly.ui.screen.group.IdentityAnswer
import app.splitevenly.ui.screen.group.IdentityClaimConfirmSheet
import app.splitevenly.ui.screen.group.submit
import app.splitevenly.ui.screen.home.JoinGroupSheet
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/** Display only, scoped to the destination that received the join. No token or money goes into navigation. */
internal data class JoinReceipt(
    val groupId: GroupId,
    val groupName: String,
    val emoji: String,
    val roster: List<String>,
    val claimed: Map<String, String>,
    val alreadyMember: Boolean,
) {
    val message: String?
        get() = when {
            alreadyMember -> null
            claimed.isEmpty() -> "You joined $groupName"
            else -> "You joined as ${joinNames(claimed.values.toList())}"
        }

    // The preview only supplies display names. Remove one occurrence per pick for display, never for a write.
    fun memberNames(includeClaims: Boolean): List<String> {
        if (alreadyMember) return roster
        val others = roster.toMutableList()
        if (includeClaims) claimed.values.forEach { others.remove(it) }
        return listOf("You") + others
    }
}

internal class GroupArrival : ViewModel() {
    var receipt by mutableStateOf<JoinReceipt?>(null)
}

internal fun NavBackStackEntry.groupArrival(): GroupArrival =
    ViewModelProvider.create(this, viewModelFactory { initializer { GroupArrival() } })[GroupArrival::class]

internal enum class JoinRequest { Preview, History, Confirm }

internal data class JoinState(
    val preview: InvitePreview? = null,
    val picked: Set<String> = emptySet(),
    val newMember: Boolean = false,
    val confirmation: IdentityAnswer? = null,
    val request: JoinRequest? = null,
    val error: String? = null,
    val expired: Boolean = false,
    val shake: Int = 0,
) {
    val busy get() = request != null
    val selected get() = picked.mapNotNull { id -> preview?.candidates?.find { it.userId.value == id } }
    val label: String
        get() = when {
            busy -> "Joining…"
            newMember -> "Join as a new member"
            picked.isNotEmpty() -> "Join as ${joinNames(selected.map { capitalizeName(it.displayName) })}"
            preview != null -> "Join ${preview.name}"
            else -> "Join"
        }
}

/** The only write transitions are Join as a new member and the money sheet's explicit Yes. */
internal class InviteJoin(
    private val previewInvite: suspend () -> AppResult<InvitePreview?>,
    private val inviteClaimPreview: suspend (GroupId, UnclaimedName) -> AppResult<ClaimPreview?>,
    private val confirmInvite: suspend () -> AppResult<Group>,
    private val open: suspend (JoinReceipt, IdentityAnswer?) -> Unit,
) {
    var state by mutableStateOf(JoinState())
        private set

    suspend fun load(changed: Boolean = false) {
        state = JoinState(request = JoinRequest.Preview)
        when (val result = previewInvite()) {
            is AppResult.Err -> fail(result.error)
            is AppResult.Ok -> {
                val invite = result.value
                when {
                    invite == null -> state = JoinState(expired = true)
                    invite.alreadyMember -> open(invite.receipt(emptyList()), null)
                    else -> state = JoinState(
                        preview = invite,
                        error = if (changed) "The names have changed. Pick again." else null,
                    )
                }
            }
        }
    }

    /** Null is the explicit new-member row. Empty selection remains a distinct, unanswered state. */
    fun toggle(id: String?) {
        val s = state
        if (s.busy || s.confirmation != null || s.preview == null) return
        state = when {
            id == null -> s.copy(picked = emptySet(), newMember = !s.newMember, error = null)
            s.preview.candidates.none { it.userId.value == id } -> return
            else -> s.copy(picked = if (id in s.picked) s.picked - id else s.picked + id, newMember = false, error = null)
        }
    }

    fun dismissSheet() {
        state = state.copy(confirmation = null)
    }

    suspend fun join() {
        val s = state
        if (s.busy || s.expired || s.confirmation != null) return
        val invite = s.preview ?: return load()
        if (!s.newMember && s.picked.isEmpty()) {
            state = s.copy(error = "Pick your name, or choose \"No, I'm new here\".", shake = s.shake + 1)
            return
        }
        val others = invite.candidates.map { it.userId.value }.filterNot { it in s.picked }
        if (s.newMember) return accept(invite, IdentityAnswer(emptyList(), others))

        state = s.copy(request = JoinRequest.History, error = null)
        val people = mutableListOf<ClaimConfirmPersonUi>()
        for (person in s.selected) {
            when (val result = inviteClaimPreview(invite.groupId, person)) {
                is AppResult.Err -> return fail(result.error)
                is AppResult.Ok -> {
                    // The name may have been claimed or the link rotated between the two reads.
                    val history = result.value ?: return load(changed = true)
                    people += ClaimConfirmPersonUi(person.userId.value, history)
                }
            }
        }
        state = state.copy(request = null, confirmation = IdentityAnswer(people, others))
    }

    suspend fun confirm() {
        if (state.busy) return
        val invite = state.preview ?: return
        val answer = state.confirmation ?: return
        accept(invite, answer)
    }

    private suspend fun accept(invite: InvitePreview, answer: IdentityAnswer) {
        state = state.copy(request = JoinRequest.Confirm, error = null)
        when (val result = confirmInvite()) {
            is AppResult.Err -> fail(result.error)
            is AppResult.Ok -> {
                val group = result.value
                if (group.id != invite.groupId) {
                    state = JoinState(expired = true)
                    return
                }
                open(invite.receipt(answer.claim).copy(groupName = group.name, emoji = group.emoji), answer)
            }
        }
    }

    private fun InvitePreview.receipt(claim: List<ClaimConfirmPersonUi>) = JoinReceipt(
        groupId, name, emoji, memberNames.map { capitalizeName(it.ifBlank { "Member" }) },
        claim.associate { it.id to it.name }, alreadyMember,
    )

    private fun fail(error: AppError) {
        if (error is AppError.Backend && error.code == "GROUP_NOT_FOUND") {
            state = JoinState(expired = true)
            return
        }
        val message = when (error) {
            is AppError.Network -> "You're offline. Connect, then tap Join again."
            else -> "Couldn't join right now. Try again in a moment."
        }
        state = state.copy(request = null, confirmation = null, error = message)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun JoinRoute(
    token: String,
    onDismiss: () -> Unit,
    onMyGroups: () -> Unit,
    onOpenGroup: (JoinReceipt) -> Unit,
) {
    val groups = koinInject<GroupRepository>()
    val claims = koinInject<PlaceholderClaimCoordinator>()
    val hydration = koinInject<HydrationTracker>()
    val auth = koinInject<AuthSession>()
    val koin = getKoin()
    val analytics = remember { koin.getOrNull<EvAnalytics>() }
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    key(token, userId) {
        val me = userId
        val scope = rememberCoroutineScope()
        val join = remember {
            me?.let {
                InviteJoin(
                    previewInvite = { groups.previewInvite(token, me) },
                    inviteClaimPreview = { gid, person ->
                        groups.inviteClaimPreview(token, gid, person.userId, person.displayName)
                    },
                    confirmInvite = { groups.confirmInvite(token, me) },
                    open = { receipt, answer ->
                        val gid = receipt.groupId
                        if (answer != null) {
                            claims.submit(gid, answer, me)
                            answer.claim.forEach { _ ->
                                analytics?.capture(
                                    AnalyticsEvents.PLACEHOLDER_CLAIMED,
                                    mapOf("group_id" to gid.value, "claim_source" to PlaceholderClaimSources.GROUP_JOIN),
                                )
                            }
                        } else if (groups.observeMembers(gid).first().none { it.userId == me }) {
                            // Member on another phone, cache still cold. Opening doesn't need a membership write.
                            hydration.markGroupPending(gid.value)
                            hydration.refreshDetached(me.value)
                        }
                        onOpenGroup(receipt)
                    },
                )
            }
        }
        LaunchedEffect(join) { join?.load() }
        val state = join?.state ?: JoinState()
        val committing = state.request == JoinRequest.Confirm
        BackHandler(enabled = committing) { }
        JoinGroupSheet(
            state = state,
            onDismiss = { if (!committing) onDismiss() },
            onMyGroups = onMyGroups,
            onToggle = { join?.toggle(it) },
            onJoin = { scope.launch { join?.join() } },
        )
        state.confirmation?.let { answer ->
            IdentityClaimConfirmSheet(
                people = answer.claim,
                joining = state.busy,
                onConfirm = { scope.launch { join?.confirm() } },
                onCancel = { join?.dismissSheet() },
            )
        }
    }
}
