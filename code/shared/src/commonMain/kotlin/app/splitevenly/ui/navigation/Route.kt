package app.splitevenly.ui.navigation

import app.splitevenly.platform.PlaceholderClaimSources
import kotlinx.serialization.Serializable

/**
 * Type-safe navigation routes (06 §4.5) — Compose Navigation Multiplatform, no string routes.
 *
 * Modeling notes:
 * - The in-group tabs (Expenses/Balances/Conflicts/Overview) are **state inside one [GroupHome]
 *   destination**, not separate destinations — back should leave the group, not cycle tabs. The
 *   [GroupHome.tab] arg lets a deep link / notification open a specific tab.
 * - [NewGroup] is a real full-screen destination (back arrow, no scrim) — it used to be a bottom
 *   sheet, but a sheet with no drag affordance and tap-outside-only dismissal read as broken to a
 *   first-time tester. [Join] still renders as a dialog-style destination so the
 *   screen behind stays visible under a (now lighter) scrim — see [EvSheetScaffold]/[EvModalScaffold].
 *   The expenses-tab Filter sheet is instead a local overlay inside [GroupExpensesRoute], and the
 *   settle sheets are local overlays inside [ExpenseDetailRoute] / [SettlePersonScreen] (not route
 *   pushes), so the screen underneath stays rendered and neither leaves its back-stack entry.
 */
sealed interface Route {
    // ── Auth & onboarding ──────────────────────────────────────────────
    // First-launch product intro carousel — shown once before sign-in (device-local flag), distinct
    // from [Onboarding] below which is the post-auth profile-capture flow for new accounts.
    @Serializable data object Welcome : Route

    @Serializable data object SignIn : Route

    @Serializable data object MagicLink : Route

    @Serializable data object Onboarding : Route

    // ── Home ───────────────────────────────────────────────────────────
    @Serializable data object Home : Route

    @Serializable data object NewGroup : Route // full-screen

    /**
     * Archived + Recently deleted on one screen. [filter] is a `HomeFilter.key` (a String, never the
     * enum: an enum nav arg crashes the NavHost on Kotlin/Native). [showDeleted] opens that card first.
     */
    @Serializable data class PutAway(
        val filter: String = "all",
        val showDeleted: Boolean = false,
    ) : Route

    @Serializable data object JoinByLink : Route // sheet — paste an invite manually

    // ── Quick splits (docs/features/one-time-splits.md) ─────────────────
    // A quick split is a hidden one-bill group. [QuickSplit] is the only way into one: it resolves the
    // group's bill and lands on it (or resumes the editor), so no group screen is ever shown for it.
    @Serializable data object QuickSplitNew : Route

    @Serializable data class QuickSplit(
        val groupId: String,
        val justCreated: Boolean = false,
    ) : Route

    // Make a group from one-time bills (docs/features/make-group-from-bills.md): pick the bills, then name it.
    // [anchorGroupId] is the one-time bill's hidden group the user started from; [preselect] is a
    // comma-joined list of more of them to tick (the Home card's whole set).
    @Serializable data class MakeGroup(
        val anchorGroupId: String,
        val preselect: String = "",
    ) : Route

    @Serializable data class Join(
        val token: String,
    ) : Route // sheet + deep link

    // ── Group (single host; tabs are internal state) ───────────────────
    // [tab] is the GroupTab *name* (a plain String) rather than the enum itself: Compose Navigation
    // can only auto-derive a NavType for an enum via JVM reflection, which Kotlin/Native (iOS) lacks —
    // an enum arg here crashes the whole NavHost on iOS. String is a built-in NavType on every target.
    @Serializable data class GroupHome(
        val groupId: String,
        val tab: String = "Expenses",
    ) : Route

    @Serializable data class Search(
        val groupId: String,
    ) : Route

    // ── Expense ────────────────────────────────────────────────────────
    @Serializable data class ExpenseDetail(
        val groupId: String,
        val expenseId: String,
    ) : Route // + deep link

    @Serializable data class AddExpense(
        val groupId: String,
        val draftId: String? = null,
    ) : Route

    @Serializable data class EditExpense(
        val groupId: String,
        val expenseId: String,
    ) : Route

    // ── Split the bill (itemized) ──────────────────────────────────────
    // Only used to EDIT an existing itemized bill now (from the claim screen). Creating an itemized bill
    // happens in-place on the unified Add-expense editor's "By what each had" body.
    @Serializable data class SplitBill(
        val groupId: String,
        val expenseId: String? = null,
    ) : Route // edit menu

    // Every saved-bill entry (just saved, group home, expense details) lands here first: how will people
    // pick the items. justSaved only switches first-visit copy; neither choice clears claims.
    @Serializable data class FinishBill(
        val groupId: String,
        val expenseId: String,
        val justSaved: Boolean = false,
    ) : Route

    // The phone accordion. focusItemId opens that line first ("Assign it" when no visit is on the stack).
    @Serializable data class ClaimBill(
        val groupId: String,
        val expenseId: String,
        val focusItemId: String? = null,
    ) : Route

    // Partial or complete review of per-person totals; every exit lands on expense details.
    @Serializable data class BillReview(
        val groupId: String,
        val expenseId: String,
    ) : Route

    // ── The payer's three web-claim screens (WEB_CLAIM_SPEC.md §3.9) ───
    // All three hang off the live claim screen, not the expense detail: the phone-holder is already
    // there while the table is claiming, and that is the only moment any of them are wanted.
    @Serializable data class ReviewBillEdits(
        val groupId: String,
        val expenseId: String,
    ) : Route

    @Serializable data class BillClaimProgress(
        val groupId: String,
        val expenseId: String,
    ) : Route

    @Serializable data class ShareBillLink(
        val groupId: String,
        val expenseId: String,
    ) : Route

    // ── People tab (docs/features/people-tab.md) ───────────────────────
    @Serializable data class Person(
        val personKey: String,
        /** The People filter it was opened from, as [app.splitevenly.domain.people.key] ("all", "one", "g:<id>"). */
        val scope: String = "all",
    ) : Route

    @Serializable data class Payments(
        val scope: String = "all",
    ) : Route

    @Serializable data class LinkNames(
        val personKey: String,
    ) : Route

    // ── Settle ─────────────────────────────────────────────────────────
    @Serializable data class SettlePerson(
        val groupId: String,
        val peerUserId: String,
        /** Open on "<peer> paid you" (the peer owes the viewer) rather than "Pay <peer>". */
        val received: Boolean = false,
        val currency: String? = null,
    ) : Route

    // ── Settings / reconcile ───────────────────────────────────────────
    // Profile/Settings is no longer a standalone route — it's the Settings tab of the root [MainShell]
    // (rendered at [Home]). PaymentHandles is still a pushed sub-screen of that tab.
    @Serializable data class GroupSettings(
        val groupId: String,
    ) : Route

    @Serializable data class EditCategories(
        val groupId: String,
    ) : Route

    @Serializable data object PaymentHandles : Route

    // In-app feedback (ADMIN_FEEDBACK_SPEC.md §4.1). Reached from the Settings row and from the
    // expense-detail error state, which is why it is a route rather than a sheet owned by Settings.
    @Serializable data object Feedback : Route

    // source is one of PlaceholderClaimSources.GROUP_HOME / GROUP_SETTINGS — which door opened this
    // same screen, for placeholder_claimed's claim_source property.
    @Serializable data class Reconcile(
        val groupId: String,
        val source: String = PlaceholderClaimSources.GROUP_HOME,
    ) : Route
}

/** In-group bottom-nav tabs. Conflicts is shown only when there is an unresolved count. */
@Serializable
enum class GroupTab { Expenses, Balances, Conflicts, Overview }
