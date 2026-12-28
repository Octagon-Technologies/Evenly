package app.splitevenly.ui.screen.settings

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.Debt
import app.splitevenly.domain.fx.CurrencyInfo
import app.splitevenly.domain.fx.FxCurrencyDefaults
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EmojiDeck
import app.splitevenly.ui.components.EmojiDraft
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvCurrencyPickerModal
import app.splitevenly.ui.components.EvEmojiDefaultDeck
import app.splitevenly.ui.components.EvEmojiPicker
import app.splitevenly.ui.components.EvGroupNameAndEmoji
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvModalScaffold
import app.splitevenly.ui.components.EvSectionLabel
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.bringIntoViewOnFocus
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.screen.group.MemberRow
import app.splitevenly.ui.screen.moderation.MemberActionsSheet
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * A member as shown on the Group settings roster. [role] is "Admin", "No account", "Left", or "".
 * "No account" replaced "Placeholder": placeholder is our word for it, not the user's.
 */
data class MemberRowUi(
    val userId: String,
    val name: String,
    val role: String = "",
    val isMe: Boolean = false,
)

/** 17 · Group settings (design/src/screens-settings.jsx). */
@Composable
fun GroupSettingsScreen(
    groupName: String = "Tulum Trip",
    groupEmoji: String = "🏝️",
    recentEmojis: EmojiDeck = EvEmojiDefaultDeck,
    baseCurrency: String = "USD",
    currencies: List<CurrencyInfo> = FxCurrencyDefaults.fallback,
    onChangeCurrency: (String) -> Unit = {},
    members: List<MemberRowUi> =
        listOf(
            MemberRowUi("u1", "Alex Rivera", "Admin", isMe = true),
            MemberRowUi("u2", "Andrew Park", "Admin"),
            MemberRowUi("u3", "Bob Lin"),
            MemberRowUi("u4", "Maya Kapoor"),
            MemberRowUi("u5", "Tyler Reed", "No account"),
        ),
    inviteLink: String = "https://split-evenly.app/j/8Kk2-Tulum",
    storageUsedBytes: Long = 212L * 1024 * 1024,
    onBack: () -> Unit = {},
    onRename: (name: String, emoji: String, emojiDraft: EmojiDraft) -> Unit = { _, _, _ -> },
    onCopyInvite: () -> Unit = {},
    onShareInvite: () -> Unit = {},
    onRemoveMember: (MemberRowUi) -> Unit = {},
    blockedIds: Set<String> = emptySet(),
    onReportMember: (MemberRowUi) -> Unit = {},
    onBlockMember: (MemberRowUi) -> Unit = {},
    onUnblockMember: (MemberRowUi) -> Unit = {},
    /** Set true to open the leave confirm from outside (the block sheet's "leave the group"). */
    leaveRequested: Boolean = false,
    onLeaveRequestHandled: () -> Unit = {},
    onEditCategories: () -> Unit = {},
    exporting: Boolean = false,
    exportNote: String? = null,
    onExportCsv: () -> Unit = {},
    onArchive: () -> Unit = {},
    onLeave: () -> Unit = {},
    /** "You still owe Bob $9.00" for the leave confirm ([unpaidBeforeLeaving]); null when nothing is owed. */
    leaveOwed: String? = null,
    /**
     * What deleting would cost, counted from the real group. Loaded by the Route when the screen
     * opens rather than when the sheet does, so the sheet never renders a half-empty set of facts.
     */
    deleteImpact: GroupDeleteImpactUi = GroupDeleteImpactUi(),
    onDelete: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    var showRename by remember { mutableStateOf(false) }
    var showCurrencyPicker by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var showLeave by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<MemberRowUi?>(null) }
    var memberTarget by remember { mutableStateOf<MemberRowUi?>(null) }
    LaunchedEffect(leaveRequested) {
        if (leaveRequested) {
            showLeave = true
            onLeaveRequestHandled()
        }
    }

    Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding()) {
        EvTopBar(
            title = "Group settings",
            navIcon = { EvIconButton(EvIcons.Back, onBack) },
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── About ──────────────────────────────────────────
            SettingsGroup("About") {
                SettingsRow(icon = EvIcons.Sparkle, label = "Emoji & name", value = if (groupEmoji.isBlank()) groupName else "$groupEmoji $groupName", onClick = {
                    showRename =
                        true
                })
                SettingsRow(icon = EvIcons.Globe, label = "Base currency", value = baseCurrency, last = true, onClick = {
                    showCurrencyPicker =
                        true
                })
            }
            Text(
                "Changing base currency re-converts past expenses at today's rate.",
                modifier = Modifier.offset(y = (-8).dp).padding(horizontal = 4.dp),
                style = t.caption,
            )

            // ── Share group ────────────────────────────────────
            SettingsGroup("Share group") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier
                                .size(64.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.surface)
                                .border(1.dp, c.border, RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            EvIcon(EvIcons.Qr, size = 40.dp, tint = c.ink)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Invite link", style = t.itemTitle)
                            Text(
                                inviteLink.removePrefix("https://"),
                                style = t.caption.copy(color = c.ink2, fontFamily = EvenlyTheme.monoFamily),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EvButton(
                            "Share link",
                            onShareInvite,
                            modifier = Modifier.weight(1f),
                            leadingIcon = EvIcons.Share,
                            small = true,
                        )
                        EvButton(
                            "Copy link",
                            onCopyInvite,
                            modifier = Modifier.weight(1f),
                            variant = ButtonVariant.Secondary,
                            leadingIcon = EvIcons.Copy,
                            small = true,
                        )
                    }
                }
            }

            // ── Members ────────────────────────────────────────
            SettingsGroup("Members · ${members.size}") {
                members.forEachIndexed { i, m ->
                    MemberRow(
                        m,
                        showDivider = i > 0,
                        onClick =
                            when {
                                m.isMe -> null

                                // Nobody is behind the name, so there is no one to report or block.
                                m.role == "No account" -> ({ removeTarget = m })

                                else -> ({ memberTarget = m })
                            },
                    )
                }
            }

            // ── Categories ─────────────────────────────────────
            SettingsGroup("Categories") {
                SettingsRow(icon = EvIcons.Tag, label = "Edit categories", value = "8 active", last = true, onClick = onEditCategories)
            }

            // ── Storage ────────────────────────────────────────
            SettingsGroup("Storage") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Receipts & images",
                            style = t.itemTitle,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "${formatBytes(storageUsedBytes)} used",
                            style = t.caption.copy(color = c.ink2, fontFamily = EvenlyTheme.monoFamily),
                        )
                    }
                }
            }

            // ── Export ─────────────────────────────────────────
            // Was three rows (CSV, JSON, PDF), none of which had an onClick: three buttons that did
            // nothing, which is the dead end AGENTS.md §7 forbids. One row that works replaces them.
            // Export is free; membership authorization is enforced by the server.
            SettingsGroup("Export") {
                SettingsRow(
                    icon = EvIcons.Download,
                    label = if (exporting) "Preparing your file…" else "Export CSV",
                    value = exportNote,
                    last = true,
                    // Live while exporting too, so a double tap is a no-op rather than a dead control.
                    onClick = { if (!exporting) onExportCsv() },
                )
            }

            // ── Danger zone ────────────────────────────────────
            // Each subtitle answers the only question that matters here: WHO does this affect. Archive
            // is you, Leave is you, Delete is everyone, and nothing about the three labels says so.
            SettingsGroup("Danger zone") {
                SettingsRow(
                    icon = EvIcons.Archive,
                    label = "Archive group",
                    subtitle = "Hides it from your list. Nobody else is affected.",
                    onClick = onArchive,
                )
                SettingsRow(
                    icon = EvIcons.Back,
                    label = "Leave group",
                    subtitle = "You leave. The group stays for everyone else.",
                    danger = true,
                    showChevron = false,
                    onClick = { showLeave = true },
                )
                SettingsRow(
                    icon = EvIcons.Trash,
                    label = "Delete group",
                    subtitle = "Deletes it for everyone. 30 days to undo.",
                    danger = true,
                    last = true,
                    showChevron = false,
                    onClick = { showDelete = true },
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showCurrencyPicker) {
        EvCurrencyPickerModal(
            title = "Group currency",
            currencies = currencies,
            selected = baseCurrency,
            onSelect = {
                if (it != baseCurrency) onChangeCurrency(it)
                showCurrencyPicker = false
            },
            onDismiss = { showCurrencyPicker = false },
        )
    }

    if (showRename) {
        var draft by remember { mutableStateOf(groupName) }
        var emojiDraft by remember { mutableStateOf(EmojiDraft()) }
        val draftEmoji = emojiDraft.selection(groupEmoji)
        var showEmojiPicker by remember { mutableStateOf(false) }
        EvModalScaffold(onDismiss = { showRename = false }) {
            EvGroupNameAndEmoji(
                name = draft,
                onNameChange = { draft = it },
                emoji = draftEmoji,
                onEmojiClick = { showEmojiPicker = true },
            )
            Box(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                EvButton(
                    "Save",
                    {
                        if (draft.isNotBlank()) {
                            onRename(draft.trim(), draftEmoji, emojiDraft)
                            showRename = false
                        }
                    },
                    enabled = draft.isNotBlank(),
                )
            }
            Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                EvButton("Cancel", { showRename = false }, variant = ButtonVariant.Dismiss)
            }
        }
        if (showEmojiPicker) {
            EvEmojiPicker(
                name = draft,
                selected = draftEmoji,
                recents = emojiDraft.deckFrom(recentEmojis),
                onSelect = { emojiDraft = emojiDraft.select(it) },
                onDismiss = { showEmojiPicker = false },
            )
        }
    }

    if (showDelete) {
        DeleteGroupSheet(
            groupName = groupName,
            impact = deleteImpact,
            onDismiss = { showDelete = false },
            onConfirm = {
                showDelete = false
                onDelete()
            },
        )
    }

    if (showLeave) {
        LeaveGroupSheet(
            groupName = groupName,
            owed = leaveOwed,
            onDismiss = { showLeave = false },
            onConfirm = {
                showLeave = false
                onLeave()
            },
        )
    }

    memberTarget?.let { target ->
        fun then(action: (MemberRowUi) -> Unit): () -> Unit =
            {
                memberTarget = null
                action(target)
            }
        MemberActionsSheet(
            name = capitalizeName(target.name),
            blocked = target.userId in blockedIds,
            onReport = then(onReportMember),
            onBlock = then(onBlockMember),
            onUnblock = then(onUnblockMember),
            onRemove = then { removeTarget = it },
            onDismiss = { memberTarget = null },
        )
    }

    removeTarget?.let { target ->
        EvModalScaffold(onDismiss = { removeTarget = null }) {
            Text(
                "Remove ${capitalizeName(target.name)}?",
                style = t.sheetTitle,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Text("They'll be removed from the group. Their past expenses and balances stay intact.", style = t.description)
            Box(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                EvButton("Remove", {
                    onRemoveMember(target)
                    removeTarget = null
                }, variant = ButtonVariant.Danger)
            }
            Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                EvButton("Cancel", { removeTarget = null }, variant = ButtonVariant.Dismiss)
            }
        }
    }
}

/**
 * Humane byte size: integer B/KB/MB, one decimal for GB (e.g. "212 MB", "1.4 GB"). There's no enforced
 * quota, so this renders just the amount — the Storage row appends " used".
 */
private fun formatBytes(bytes: Long): String {
    val kb = 1024L
    val mb = kb * 1024
    val gb = mb * 1024
    return when {
        bytes >= gb -> {
            val tenths = (bytes * 10 + gb / 2) / gb // round to one decimal
            "${tenths / 10}.${tenths % 10} GB"
        }

        bytes >= mb -> {
            "${(bytes + mb / 2) / mb} MB"
        }

        bytes >= kb -> {
            "${(bytes + kb / 2) / kb} KB"
        }

        else -> {
            "$bytes B"
        }
    }
}

/** The JSX `Group` helper — a section label over a clipped `.sc-card` of rows. */
@Composable
private fun SettingsGroup(
    label: String,
    content: @Composable () -> Unit,
) {
    Column {
        EvSectionLabel(label)
        EvCard { content() }
    }
}

/**
 * The facts a delete confirmation states, all counted from the real group.
 *
 */
data class GroupDeleteImpactUi(
    val memberCount: Int = 0,
    val expenseCount: Int = 0,
    val receiptCount: Int = 0,
    val unsettledCount: Int = 0,
)

/**
 * "Delete for everyone", gated behind typing the group's name.
 *
 * The friction is deliberate and unconditional. Any active member can delete, the delete removes five
 * people's shared financial history at once, and the two rows above this one in the danger zone
 * ("Archive", "Leave") are both harmless and adjacent. Typing the name is the cheapest gate that
 * cannot be passed by muscle memory.
 */
@Composable
internal fun DeleteGroupSheet(
    groupName: String,
    impact: GroupDeleteImpactUi,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    var typed by remember { mutableStateOf("") }
    var showMismatch by remember { mutableStateOf(false) }
    val matches = typed.trim().equals(groupName.trim(), ignoreCase = true)

    EvModalScaffold(onDismiss = onDismiss) {
        Text("Delete $groupName?", style = t.sheetTitle)
        Text(
            // Falls back to the count-free wording rather than printing "all 0 members" in the window
            // between the sheet opening and the counts landing. A confirmation that states a visibly
            // wrong fact undoes the work the rest of this sheet is doing.
            if (impact.memberCount > 0) {
                "This deletes the group for all ${impact.memberCount} " +
                    "${if (impact.memberCount == 1) "member" else "members"}, not just you."
            } else {
                "This deletes the group for everyone in it, not just you."
            },
            style = t.description,
            modifier = Modifier.padding(top = 6.dp),
        )

        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 14.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.surface)
                .padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            // Suppressed entirely on an empty group: "0 expenses go with it" is a true sentence that
            // reads like a glitch, and the header above already says what deleting costs.
            if (impact.expenseCount > 0 || impact.receiptCount > 0) {
                ImpactLine(
                    EvIcons.Receipt,
                    "${impact.expenseCount} ${if (impact.expenseCount == 1) "expense" else "expenses"}" +
                        if (impact.receiptCount > 0) {
                            " and ${impact.receiptCount} ${if (impact.receiptCount == 1) "receipt" else "receipts"} go with it"
                        } else {
                            " go with it"
                        },
                )
            }
            // Only when money is actually outstanding, and the only line that gets the warning color.
            if (impact.unsettledCount > 0) {
                ImpactLine(
                    EvIcons.Alert,
                    "${impact.unsettledCount} ${if (impact.unsettledCount == 1) "balance is" else "balances are"} " +
                        "still unsettled. Nobody will be able to see or settle them.",
                    tint = c.credit,
                )
            }
            ImpactLine(EvIcons.Clock, "Anyone in the group can restore it for 30 days")
            ImpactLine(EvIcons.Trash, "After that it is gone for good, including from our servers")
        }

        // One block, so the keyboard never leaves the field in view with the buttons hidden below it.
        Column(Modifier.bringIntoViewOnFocus()) {
            Text(
                "Type $groupName to confirm",
                style = t.fieldLabel,
                modifier = Modifier.padding(top = 16.dp, bottom = 6.dp),
            )
            EvTextField(
                typed,
                {
                    typed = it
                    showMismatch = false
                },
                placeholder = "Group name",
            )
            // The button stays live and explains on tap rather than greying out (ui/AGENTS.md: never a
            // silent dead end). A disabled button here would leave someone tapping a dead control with no
            // idea the field above it is what is stopping them.
            if (showMismatch) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    EvIcon(EvIcons.Alert, size = 14.dp, tint = c.danger)
                    Text("That does not match. Type $groupName exactly.", style = t.caption.copy(color = c.danger))
                }
            }

            Box(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                EvButton(
                    "Delete for everyone",
                    { if (matches) onConfirm() else showMismatch = true },
                    variant = ButtonVariant.Danger,
                )
            }
            Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                EvButton("Cancel", onDismiss, variant = ButtonVariant.Dismiss)
            }
        }
    }
}

/**
 * "Leave group", confirmed with a second tap.
 *
 * Lighter than [DeleteGroupSheet] on purpose: leaving only affects the viewer and the group carries on,
 * so a plain confirm is enough to stop a stray tap on the row without the type-the-name gate.
 */
@Composable
internal fun LeaveGroupSheet(
    groupName: String,
    owed: String? = null,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val t = EvenlyTheme.text
    EvModalScaffold(onDismiss = onDismiss) {
        Text("Leave $groupName?", style = t.sheetTitle)
        Text(
            "It will disappear from your list. The group, its expenses and balances stay for everyone else.",
            style = t.description,
            modifier = Modifier.padding(top = 6.dp),
        )
        owed?.let {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(EvenlyTheme.colors.surface)
                    .padding(13.dp),
            ) {
                ImpactLine(EvIcons.Alert, "$it. Leaving doesn't clear it.", tint = EvenlyTheme.colors.credit)
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 16.dp)) {
            EvButton("Leave", onConfirm, variant = ButtonVariant.Danger)
        }
        Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            EvButton("Cancel", onDismiss, variant = ButtonVariant.Dismiss)
        }
    }
}

/**
 * What [me] would still owe after leaving, named per person up to two people and counted beyond that so the
 * sheet stays one line. Null when nothing is owed. One person can carry two currencies when no rate joins them.
 */
internal fun unpaidBeforeLeaving(
    debts: List<Debt>,
    me: UserId?,
    nameOf: (UserId) -> String?,
): String? {
    val mine = debts.filter { it.debtorUserId == me }.groupBy { it.creditorUserId }
    if (mine.isEmpty()) return null
    if (mine.size > 2) return "You still owe money to ${mine.size} people"
    val people =
        mine.map { (creditor, owed) ->
            val amounts = owed.joinToString(" + ") { moneySubunits(it.amountSubunits, it.currency) }
            "${nameOf(creditor)?.let(::capitalizeName) ?: "someone"} $amounts"
        }
    return "You still owe ${people.joinToString(" and ")}"
}

@Composable
private fun ImpactLine(
    icon: ImageVector,
    text: String,
    tint: Color = EvenlyTheme.colors.ink3,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        EvIcon(icon, size = 15.dp, tint = tint, modifier = Modifier.padding(top = 2.dp))
        Text(text, style = t.description)
    }
}

/**
 * The JSX `SetRow` — icon + label + optional value + chevron (or red, chevron-less for danger).
 *
 * [subtitle] exists for the danger zone, where three rows do three very different things to three
 * different sets of people and the labels alone cannot say which.
 */
@Composable
private fun SettingsRow(
    label: String,
    icon: ImageVector? = null,
    value: String? = null,
    subtitle: String? = null,
    danger: Boolean = false,
    last: Boolean = false,
    showChevron: Boolean = true,
    onClick: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val fg = if (danger) c.danger else c.ink
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(if (!last) Modifier.topHairline(c.border) else Modifier)
                .clickable(onClick = onClick)
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        icon?.let { EvIcon(it, size = 20.dp, tint = if (danger) c.danger else c.ink2) }
        Column(Modifier.weight(1f)) {
            Text(label, style = t.rowTitle.copy(color = fg), textAlign = TextAlign.Start)
            subtitle?.let { Text(it, style = t.caption, modifier = Modifier.padding(top = 2.dp)) }
        }
        value?.let { Text(it, style = t.rowValue) }
        if (!danger && showChevron) EvIcon(EvIcons.ChevR, size = 15.dp, tint = c.ink3)
    }
}

@Preview
@Composable
private fun GroupSettingsPreview() {
    EvenlyTheme { GroupSettingsScreen() }
}
