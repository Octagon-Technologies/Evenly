package app.splitevenly.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.export.ExportOutcome
import app.splitevenly.domain.export.GroupExporter
import app.splitevenly.domain.group.InviteLink
import app.splitevenly.domain.moderation.ReportKind
import app.splitevenly.domain.moderation.ReportTarget
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.platform.PlatformShare
import app.splitevenly.platform.SecureStorage
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSkeleton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.screen.group.ExpensePlaceholders
import app.splitevenly.ui.screen.group.toMemberRows
import app.splitevenly.ui.screen.settings.GroupDeleteImpactUi
import app.splitevenly.ui.screen.settings.GroupSettingsScreen
import app.splitevenly.ui.screen.settings.unpaidBeforeLeaving
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** Group settings, wired: streams the group + members; renames, copies the invite, and leaves (F4). */
@Composable
fun GroupSettingsRoute(
    groupId: String,
    onBack: () -> Unit,
    onLeft: () -> Unit,
    onEditCategories: () -> Unit = {},
) {
    val groups = koinInject<GroupRepository>()
    val auth = koinInject<AuthSession>()
    val gid = remember(groupId) { GroupId(groupId) }
    // Settings also exposes member counts, removal and delete impact. They need the full roster.
    val hydration = koinInject<HydrationTracker>()
    val readiness by remember(gid) {
        hydration.observePendingGroup(groupId).map { it ?: ListReadiness.Ready }
    }.collectAsStateWithLifecycle(null)
    val roster by remember(gid, readiness) {
        if (readiness == ListReadiness.Ready) groups.observeMembers(gid) else flowOf(null)
    }.collectAsStateWithLifecycle(null)
    val members = roster
    if (readiness != ListReadiness.Ready || members == null) {
        Column(Modifier.fillMaxSize().background(EvenlyTheme.colors.page).systemBarsPadding()) {
            EvTopBar("Group settings", navIcon = { EvIconButton(EvIcons.Back, onBack) })
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (readiness is ListReadiness.Failed) {
                    ExpensePlaceholders(true, onRetry = { auth.currentUserId.value?.let { hydration.refreshDetached(it.value) } })
                } else {
                    repeat(3) { EvSkeleton(height = 56.dp, radius = 14.dp) }
                }
            }
        }
        return
    }
    val group by remember(gid) { groups.observeGroup(gid) }.collectAsStateWithLifecycle(null)
    val storageUsedBytes by remember(gid) { groups.observeStorageUsedBytes(gid) }.collectAsStateWithLifecycle(0L)
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val share = koinInject<PlatformShare>()
    val checkInvite = rememberInviteCheck()
    var verified by rememberShownInvite(group, userId, checkInvite)
    val inviteLink = verified?.let { InviteLink.url(it) } ?: "Tap Share to check the link"

    // The delete confirm sheet's facts. Loaded when the screen opens rather than when the sheet does,
    // so the sheet never renders half-empty; five indexed counts, re-read whenever the roster or the
    // expense list changes underneath so a stale "24 expenses" can't outlive the group it describes.
    var deleteImpact by remember(gid) { mutableStateOf(GroupDeleteImpactUi()) }
    LaunchedEffect(gid, members.size, storageUsedBytes) {
        val impact = groups.deleteImpact(gid)
        deleteImpact =
            GroupDeleteImpactUi(
                memberCount = impact.memberCount,
                expenseCount = impact.expenseCount,
                receiptCount = impact.receiptCount,
                unsettledCount = impact.unsettledCount,
            )
    }

    // Export is free for every group; the server still enforces membership authorization.
    val exporter = koinInject<GroupExporter>()
    var exporting by remember { mutableStateOf(false) }
    var exportNote by remember { mutableStateOf<String?>(null) }

    val expenses = koinInject<ExpenseRepository>()
    val debts by remember(gid) { expenses.observeBalances(gid) }.collectAsStateWithLifecycle(emptyList())
    val leaveOwed = unpaidBeforeLeaving(debts, userId) { id -> members.firstOrNull { it.userId == id }?.displayName }

    val rows = members.toMemberRows(userId)
    val storage = koinInject<SecureStorage>()
    var recentEmojis by rememberRecentEmojis(storage)

    val moderation = rememberModeration()
    var leaveRequested by remember { mutableStateOf(false) }

    GroupSettingsScreen(
        groupName = group?.name ?: "",
        groupEmoji = group?.emoji ?: "💸",
        recentEmojis = recentEmojis,
        baseCurrency = group?.baseCurrency ?: "USD",
        currencies = rememberFxCurrencies(),
        onChangeCurrency = { code -> scope.launch { groups.setBaseCurrency(gid, code) } },
        members = rows,
        inviteLink = inviteLink,
        storageUsedBytes = storageUsedBytes,
        exporting = exporting,
        exportNote = exportNote,
        onExportCsv = {
            exporting = true
            exportNote = null
            scope.launch {
                val name = (group?.name ?: "group").replace(Regex("[^A-Za-z0-9_-]+"), "-").trim('-').ifBlank { "group" }
                when (val outcome = exporter.exportCsv(gid.value)) {
                    is ExportOutcome.Success -> {
                        // Shared as a FILE, not text: a group's ledger pasted into a message body is
                        // unreadable and no spreadsheet app can open it.
                        share.shareFile(
                            fileName = "$name-evenly.csv",
                            mimeType = "text/csv",
                            content = outcome.csv,
                            subject = "${group?.name ?: "Group"} expenses",
                        )
                        exportNote = null
                    }

                    ExportOutcome.Offline -> {
                        exportNote = "You're offline"
                    }

                    ExportOutcome.Unavailable -> {
                        exportNote = "Not available"
                    }

                    is ExportOutcome.Failed -> {
                        exportNote = "Didn't work, try again"
                    }
                }
                exporting = false
            }
        },
        onBack = onBack,
        onRename = { name, emoji, emojiDraft ->
            scope.launch {
                if (groups.renameGroup(gid, name, emoji) is AppResult.Ok && emojiDraft.picks.isNotEmpty()) {
                    recentEmojis = storage.recordRecentEmojis(emojiDraft)
                }
            }
        },
        onCopyInvite = {
            scope.launch {
                verified = checkInvite(gid, true)
                verified?.let { clipboard.setText(AnnotatedString(InviteLink.url(it))) }
            }
        },
        onShareInvite = {
            scope.launch {
                verified = checkInvite(gid, true)
                verified?.let { share.shareText(InviteLink.shareMessage(group?.name, it), "Evenly: ${group?.name ?: "our group"}") }
            }
        },
        onRemoveMember = { row -> scope.launch { groups.removeMember(gid, UserId(row.userId)) } },
        blockedIds = moderation.blockedIds,
        onReportMember = { row ->
            moderation.report(
                ReportTarget(ReportKind.Person, row.userId, gid),
                title = row.name,
                person = ModeratedPerson(UserId(row.userId), row.name),
            )
        },
        onBlockMember = { row -> moderation.askToBlock(ModeratedPerson(UserId(row.userId), row.name)) },
        onUnblockMember = { row -> moderation.unblock(UserId(row.userId)) },
        leaveRequested = leaveRequested,
        onLeaveRequestHandled = { leaveRequested = false },
        onEditCategories = onEditCategories,
        onArchive = {
            userId?.let { me -> scope.launch { if (groups.setArchived(gid, me, archived = true) is AppResult.Ok) onLeft() } }
        },
        onLeave = {
            userId?.let { me -> scope.launch { if (groups.leaveGroup(gid, me) is AppResult.Ok) onLeft() } }
        },
        leaveOwed = leaveOwed,
        deleteImpact = deleteImpact,
        onDelete = {
            // Same exit as leaving: the group is gone from this device's list, so staying on its
            // settings screen would leave the user inside something that no longer exists.
            userId?.let { me -> scope.launch { if (groups.deleteGroup(gid, me) is AppResult.Ok) onLeft() } }
        },
    )
    ModerationHost(moderation, onLeaveGroup = { leaveRequested = true })
}
