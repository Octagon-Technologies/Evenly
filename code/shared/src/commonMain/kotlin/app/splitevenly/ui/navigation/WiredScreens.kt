package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.log.Log
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.core.time.shortDate
import app.splitevenly.domain.auth.AccountStatus
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.auth.CacheIssue
import app.splitevenly.domain.auth.NotificationPrefs
import app.splitevenly.domain.auth.OAuthProvider
import app.splitevenly.domain.auth.ThemeMode
import app.splitevenly.domain.currency.startingCurrency
import app.splitevenly.domain.expense.billWebPageUrl
import app.splitevenly.domain.feedback.FeedbackSubmitter
import app.splitevenly.domain.fx.CurrencyInfo
import app.splitevenly.domain.fx.FxCurrencyDefaults
import app.splitevenly.domain.group.DeletedGroup
import app.splitevenly.domain.group.Group
import app.splitevenly.domain.group.InviteLink
import app.splitevenly.domain.group.NewGroup
import app.splitevenly.domain.group.RecentlyDeleted
import app.splitevenly.domain.repository.FxRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.domain.repository.ProfileRepository
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.platform.AiReceiptConsent
import app.splitevenly.platform.AnalyticsConsent
import app.splitevenly.platform.AnalyticsEvents
import app.splitevenly.platform.AppForeground
import app.splitevenly.platform.AppleSignIn
import app.splitevenly.platform.EvAnalytics
import app.splitevenly.platform.NotificationPermission
import app.splitevenly.platform.NotificationPermissionStatus
import app.splitevenly.platform.PlatformShare
import app.splitevenly.platform.SecureStorage
import app.splitevenly.platform.UrlOpener
import app.splitevenly.platform.deviceCurrencyCode
import app.splitevenly.platform.isIOS
import app.splitevenly.ui.screen.auth.AccountProgressScreen
import app.splitevenly.ui.screen.auth.MagicLinkScreen
import app.splitevenly.ui.screen.auth.MagicLinkState
import app.splitevenly.ui.screen.auth.OnboardingScreen
import app.splitevenly.ui.screen.auth.PendingDeletionScreen
import app.splitevenly.ui.screen.auth.SignInScreen
import app.splitevenly.ui.screen.auth.WelcomeScreen
import app.splitevenly.ui.screen.group.GroupDeletedScreen
import app.splitevenly.ui.screen.home.DeletedGroupCardUi
import app.splitevenly.ui.screen.home.HomeFilter
import app.splitevenly.ui.screen.home.HomeScreen
import app.splitevenly.ui.screen.home.HomeUiState
import app.splitevenly.ui.screen.home.HomeViewModel
import app.splitevenly.ui.screen.home.JoinByLinkSheet
import app.splitevenly.ui.screen.home.NewGroupSheet
import app.splitevenly.ui.screen.settings.GroupDeleteImpactUi
import app.splitevenly.ui.screen.settings.PaymentHandlesScreen
import app.splitevenly.ui.screen.settings.ProfileScreen
import app.splitevenly.ui.screen.settle.appLabel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import kotlin.time.Clock
import kotlin.time.TimeSource

/**
 * Stateful wrappers that bind the (stateless, previewable) screens to ViewModels / the auth session.
 * The NavHost renders these for wired destinations; the screens themselves stay free of DI so their
 * `@Preview`s keep working.
 */

private fun CacheIssue?.message(): String? = when (this) {
    CacheIssue.PreviousAccount -> "There are unsaved changes on this phone. Sign in with the previous account and save them before switching."
    CacheIssue.UnattributedChanges -> "Evenly couldn’t verify who owns unsaved changes on this phone. Keep the app installed and contact support."
    CacheIssue.Unavailable -> "Couldn’t check saved changes on this phone. Try signing in again."
    null -> null
}

/** The session observer in EvenlyNavHost owns navigation, including browser and email callbacks. */
@Composable
fun SignInRoute(checkingAccount: Boolean, onEmail: () -> Unit) {
    val auth = koinInject<AuthSession>()
    val appleSignIn = koinInject<AppleSignIn>()
    val opener = koinInject<UrlOpener>()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val issue by auth.cacheIssue.collectAsStateWithLifecycle(initialValue = null)
    if (checkingAccount || busy) {
        AccountProgressScreen()
        return
    }
    SignInScreen(
        error = issue.message() ?: error,
        onEmail = onEmail,
        onLegal = { page ->
            if (!opener.open("https://split-evenly.app/$page")) error = "Couldn't open the link. Try again."
        },
        onProvider = provider@{ provider ->
            if (busy) return@provider
            busy = true
            error = null
            scope.launch {
                try {
                    val result = if (provider == OAuthProvider.APPLE && isIOS()) {
                        // Closing Apple's native sheet is a normal way to back out.
                        val native = (appleSignIn.signIn() as? AppResult.Ok)?.value ?: return@launch
                        auth.signInWithAppleIdToken(native.identityToken, native.rawNonce, native.fullName, native.authorizationCode)
                    } else {
                        auth.signInWithProvider(provider)
                    }
                    if (result is AppResult.Err) {
                        val name = if (provider == OAuthProvider.APPLE) "Apple" else "Google"
                        error = "Couldn't sign in with $name. Try again in a moment."
                    }
                } finally {
                    busy = false
                }
            }
        },
    )
}

@Composable
internal fun MagicLinkRoute(
    checkingAccount: Boolean,
    success: Boolean,
    onSuccess: () -> Unit,
    onBack: () -> Unit,
) {
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(MagicLinkState.Input) }
    var email by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val issue by auth.cacheIssue.collectAsStateWithLifecycle(initialValue = null)
    fun send(address: String, resend: Boolean) {
        if (checkingAccount) return
        if (resend && !state.acceptsCode || !resend && state != MagicLinkState.Input) return
        email = address
        error = null
        state = if (resend) MagicLinkState.Resending else MagicLinkState.Sending
        scope.launch {
            when (val result = auth.sendEmailOtp(address)) {
                is AppResult.Ok -> state = if (resend) MagicLinkState.Resent else MagicLinkState.Sent
                is AppResult.Err -> {
                    error = sendErrorMessage(result.error)
                    state = if (resend) MagicLinkState.Sent else MagicLinkState.Input
                }
            }
        }
    }
    // A redirect can also arrive while the address form (or the review password path) is up.
    if (checkingAccount && (state == MagicLinkState.Input || state == MagicLinkState.SigningIn || state == MagicLinkState.Sending)) {
        AccountProgressScreen()
        LaunchedEffect(success) { if (success) onSuccess() }
        return
    }
    var copiedCode by remember { mutableStateOf<String?>(null) }
    CopiedCodeEffect(active = state.isCodeStep && !success) { copiedCode = it }
    MagicLinkScreen(
        copiedCode = copiedCode,
        onCopiedCodeUsed = { copiedCode = null },
        state = when {
            success -> MagicLinkState.Success
            checkingAccount -> MagicLinkState.Verifying
            else -> state
        },
        error = issue.message() ?: error,
        onBack = {
            if (state == MagicLinkState.Input) onBack() else {
                error = null
                state = MagicLinkState.Input
            }
        },
        onSend = { send(it, resend = false) },
        onVerify = verify@{ code ->
            if (checkingAccount || !state.acceptsCode) return@verify
            error = null
            state = MagicLinkState.Verifying
            scope.launch {
                // An admitted session triggers the same observer as a magic-link tap. Stay busy
                // until that observer resolves the account, even if the exchange returns first.
                val result = auth.verifyEmailOtp(email, code)
                if (result is AppResult.Err) {
                    val failure = result.error
                    state = if (failure is AppError.Backend && failure.status in listOf(400, 401, 403, 422)) {
                        MagicLinkState.WrongCode
                    } else {
                        error = when {
                            failure is AppError.Backend && failure.status == 429 -> "Too many attempts. Wait a minute, then try again."
                            failure == AppError.SessionExpired -> "Couldn't sign in. Request another code."
                            else -> "Couldn't check your code. Check your connection and try again."
                        }
                        MagicLinkState.Sent
                    }
                }
            }
        },
        onEditCode = {
            if (state.acceptsCode) {
                error = null
                state = MagicLinkState.Sent
            }
        },
        onResend = { send(email, resend = true) },
        onPasswordSignIn = password@{ address, password ->
            if (checkingAccount || state != MagicLinkState.Input) return@password
            error = null
            state = MagicLinkState.SigningIn
            scope.launch {
                if (auth.signInWithPassword(address, password) is AppResult.Err) {
                    state = MagicLinkState.Input
                    error = "Couldn't sign in. Check the email and password."
                }
            }
        },
        onSuccess = onSuccess,
    )
}

/** Blames the address only when the server refused it; anything else would send people hunting for a typo. */
internal fun sendErrorMessage(error: AppError): String =
    when {
        error is AppError.Backend && error.status == 429 -> "Too many requests. Wait a minute, then try again."
        error is AppError.Backend && (error.status == 400 || error.status == 422) -> "Couldn't send the code. Check the address and try again."
        error is AppError.Network -> "Couldn't send the code. Check your connection and try again."
        else -> "Couldn't send the code. Try again in a minute."
    }

/**
 * First-launch product intro. Shows the [WelcomeScreen] carousel; on Skip/Get-started it stamps the
 * device-local [WELCOME_SEEN_KEY] so the carousel never shows again, then continues to sign-in.
 */
@Composable
fun WelcomeRoute(onFinished: () -> Unit) {
    val storage = koinInject<SecureStorage>()
    val koin = getKoin()
    val analytics = remember { koin.getOrNull<EvAnalytics>() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        analytics?.capture(AnalyticsEvents.ONBOARDING_STEP_VIEWED, mapOf("step" to "welcome_slides"))
    }
    WelcomeScreen(onFinish = {
        analytics?.capture(AnalyticsEvents.ONBOARDING_STEP_COMPLETED, mapOf("step" to "welcome_slides"))
        scope.launch {
            storage.putString(WELCOME_SEEN_KEY, "1")
            onFinished()
        }
    })
}

/**
 * Off since December 2026: people skipped the intro slides unread, so a first launch opens on sign-in.
 * Set to true to bring the carousel back; its screen, route and analytics are still wired.
 */
const val WELCOME_CAROUSEL_ENABLED = false

/** Device-local flag: set once the welcome carousel has been dismissed. */
const val WELCOME_SEEN_KEY = "welcome_seen"

/** First-run profile capture: persists the chosen display name + base currency, then continues. */

/** Device-local flag: set once `onboarding_completed` has fired, so a later re-open never repeats it. */
const val ONBOARDING_COMPLETED_KEY = "onboarding_completed_seen"

@Composable
fun OnboardingRoute(onFinished: () -> Unit) {
    // OnboardingScreen remembers its initial text. Read the already-published suggestion
    // synchronously on the first composition so a later emission cannot overwrite typing.
    val suggestion = koinInject<AuthSession>().suggestedProfileName.value
    val profiles = koinInject<ProfileRepository>()
    val storage = koinInject<SecureStorage>()
    val koin = getKoin()
    val analytics = remember { koin.getOrNull<EvAnalytics>() }
    val consent = koinInject<AnalyticsConsent>()
    val consentState by consent.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val profile by profiles.observeProfile().collectAsStateWithLifecycle(null)
    var savingProfile by remember { mutableStateOf(false) }
    var nameRequired by remember { mutableStateOf(false) }
    if (nameRequired) {
        SaveIssue("Enter your name", "Go back to the name step and enter a name other than “You”.") { nameRequired = false }
    }
    var profileFailed by remember { mutableStateOf(false) }
    if (profileFailed) {
        SaveIssue("Couldn't save your profile", "Your name and currency are still here. Check your connection and try again.") {
            profileFailed = false
        }
    }
    OnboardingScreen(
        initialName = profile?.displayName?.takeIf { it.isNotBlank() && it != "You" } ?: suggestion.orEmpty(),
        initialCurrency = startingCurrency(profile?.baseCurrency, deviceCurrencyCode()),
        analyticsEnabled = consentState.enabled,
        onAnalyticsChange = consent::set,
        onStepViewed = { step ->
            analytics?.capture(AnalyticsEvents.ONBOARDING_STEP_VIEWED, mapOf("step" to step))
        },
        onStepCompleted = { step ->
            // In an opt-in region, leaving the switch off is the answer; without this Home asks again at once.
            if (step == "analytics" && consentState.needsPrompt) consent.set(consentState.enabled)
            analytics?.capture(AnalyticsEvents.ONBOARDING_STEP_COMPLETED, mapOf("step" to step))
        },
        // Payment handles and notifications are not asked here: both come after a saved expense
        // (AfterSaveAskRoutes.kt), when there is a reason to say yes.
        onFinish = finish@{ name, currency ->
            if (savingProfile) return@finish
            if (name.isBlank() || name.trim() == "You") {
                nameRequired = true
                return@finish
            }
            savingProfile = true
            scope.launch {
                val saved = try {
                    profiles.updateProfile(name, currency) is AppResult.Ok
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (!saved) {
                    savingProfile = false
                    profileFailed = true
                    val uid = koin.get<AuthSession>().currentUserId.value
                    if (uid != null) koin.get<app.splitevenly.data.remote.supabase.HydrationTracker>().retry(uid.value)
                    return@launch
                }
                if (!storage.contains(ONBOARDING_COMPLETED_KEY)) {
                    analytics?.capture(AnalyticsEvents.ONBOARDING_COMPLETED)
                    storage.putString(ONBOARDING_COMPLETED_KEY, "1")
                }
                onFinished()
            }
        },
    )
}

@Composable
fun HomeRoute(
    onOpenGroup: (String) -> Unit,
    onOpenQuickSplit: (groupId: String, expenseId: String?) -> Unit,
    onNewGroup: () -> Unit,
    onJoin: () -> Unit,
    onSplitBill: () -> Unit = {},
    onOpenPutAway: (filter: HomeFilter, showDeleted: Boolean) -> Unit,
    onOpenSettings: () -> Unit = {},
    onEditExpense: (groupId: String, expenseId: String, itemized: Boolean) -> Unit = { _, _, _ -> },
    onShareQuickSplit: (groupId: String, expenseId: String) -> Unit = { _, _ -> },
    onMakeGroup: (anchorGroupId: String, preselect: String) -> Unit = { _, _ -> },
) {
    val opened = remember { TimeSource.Monotonic.markNow() }
    val vm = koinViewModel<HomeViewModel>()
    val scope = rememberCoroutineScope()
    val fx = koinInject<FxRepository>()
    val profiles = koinInject<ProfileRepository>()
    val groups = koinInject<GroupRepository>()
    val auth = koinInject<AuthSession>()
    val storage = koinInject<SecureStorage>()
    val share = koinInject<PlatformShare>()
    // True from the Share tap until the sheet is up, so a second tap can't queue a second sheet.
    var sharingGroup by remember { mutableStateOf(false) }
    val meId by auth.currentUserId.collectAsStateWithLifecycle()
    val deletedGroups by remember(meId) {
        meId?.let { groups.observeDeletedGroups(it) } ?: flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())
    // Re-read whenever the tombstone set changes, so returning from Recently deleted clears the banner.
    val seenAt by produceState(0L, deletedGroups) {
        value = storage.getString(DELETES_SEEN_KEY)?.toLongOrNull() ?: 0L
    }
    // Cold-start FX refresh (F2) — best-effort, so foreign-currency balances use today's rate.
    LaunchedEffect(Unit) { fx.refreshIfStale() }
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(vm) {
        withFrameNanos { }
        Log.d("Home visible: ${opened.elapsedNow().inWholeMilliseconds}ms")
        val loaded = vm.state.first { it !is HomeUiState.Loading }
        if (loaded is HomeUiState.Content) {
            withFrameNanos { }
            Log.d("Home groups visible: ${opened.elapsedNow().inWholeMilliseconds}ms")
        }
    }
    val profile by profiles.observeProfile().collectAsStateWithLifecycle(null)
    val name = profile?.displayName?.takeIf { it.isNotBlank() && it != "You" } ?: "there"
    val suggestion = rememberMakeGroupSuggestion(meId)
    val checkInvite = rememberInviteCheck()
    HomeScreen(
        state = state,
        userName = name,
        onOpenGroup = onOpenGroup,
        onOpenQuickSplit = onOpenQuickSplit,
        onNewGroup = onNewGroup,
        onJoin = onJoin,
        onSplitBill = onSplitBill,
        onOpenPutAway = onOpenPutAway,
        deletedAlert = deletedAlertText(deletedGroups, meId, seenAt),
        onOpenSettings = onOpenSettings,
        onRetry = vm::retry,
        onEditQuickSplit = onEditExpense,
        onShareGroup = { id ->
            if (!sharingGroup) {
                sharingGroup = true
                scope.launch {
                    val gid = GroupId(id)
                    val token = checkInvite(gid, true)
                    if (token == null) {
                        sharingGroup = false
                        return@launch
                    }
                    val name = groups.observeGroup(gid).first()?.name ?: "our group"
                    // The first iOS share sheet of a launch loads every extension on the main thread;
                    // two frames first so the menu's dismissal finishes drawing.
                    repeat(2) { withFrameNanos { } }
                    share.shareText(InviteLink.shareMessage(name, token), "Join $name on Evenly") {
                        sharingGroup = false
                    }
                }
            }
        },
        onShareQuickSplit = onShareQuickSplit,
        onMakeGroup = onMakeGroup,
        makeGroupCard = suggestion?.card,
        onMakeGroupFromCard = { suggestion?.let { onMakeGroup(it.anchorGroupId, it.preselect) } },
        onMakeGroupNotNow = { suggestion?.notNow?.invoke() },
        onMakeGroupNever = { suggestion?.never?.invoke() },
        onDeleteQuickSplit = { id -> meId?.let { me -> scope.launch { groups.deleteGroup(GroupId(id), me) } } },
        onArchive = { id -> meId?.let { me -> scope.launch { groups.setArchived(GroupId(id), me, archived = true) } } },
        onUnarchive = { id -> meId?.let { me -> scope.launch { groups.setArchived(GroupId(id), me, archived = false) } } },
        onDeleteGroup = { id -> meId?.let { me -> scope.launch { groups.deleteGroup(GroupId(id), me) } } },
        onRestoreGroup = { id -> meId?.let { me -> scope.launch { groups.restoreGroup(GroupId(id), me) } } },
        loadDeleteImpact = { id ->
            val impact = groups.deleteImpact(GroupId(id))
            GroupDeleteImpactUi(
                memberCount = impact.memberCount,
                expenseCount = impact.expenseCount,
                receiptCount = impact.receiptCount,
                unsettledCount = impact.unsettledCount,
            )
        },
    )
}

/** The last week, where the countdown earns its color. */
internal const val URGENT_DAYS_LEFT = 7

/**
 * Newest group-deletion this device has been shown, as epoch millis. Device-local in [SecureStorage],
 * exactly like `changesSeenKey`, and for the same reason: a "seen" marker is not financial data and
 * adding a synced column for a banner would cost that table's sync if it went wrong.
 *
 * The tradeoff is the same too, and it is the right way round here: a second device tells you again
 * that your group was deleted. That is a repeat of news worth hearing, not a nag.
 */
internal const val DELETES_SEEN_KEY = "groups_deleted_seen_at"

/**
 * "Andrew deleted Tulum Trip." — the in-app stand-in for a push that cannot be sent yet.
 *
 * Only for deletions by SOMEONE ELSE: the person who tapped Delete watched a confirm sheet spell the
 * consequences out and does not need to be told what they just did.
 */
private fun deletedAlertText(
    deleted: List<DeletedGroup>,
    me: UserId?,
    seenAt: Long,
): String? {
    val fresh = deleted.filter { it.deletedBy != me && it.deletedAt > seenAt }
    val newest = fresh.maxByOrNull { it.deletedAt } ?: return null
    if (fresh.size > 1) return "${fresh.size} of your groups were deleted. Tap to restore them."
    val who = newest.deletedByName?.takeIf { it.isNotBlank() }
    return if (who != null) "$who deleted ${newest.name}. Tap to restore it." else "${newest.name} was deleted. Tap to restore it."
}

/**
 * The deleted-group gate, wired. Rendered by [app.splitevenly.ui.screen.group.GroupHomeScreen] in place
 * of its four tabs once the group carries a tombstone.
 *
 * The deleter's name comes off the roster this group already has locally rather than a lookup, and
 * degrades to "This group was deleted" rather than inventing an actor when the row has not synced.
 */
@Composable
fun GroupDeletedRoute(
    groupId: String,
    groupName: String,
    groupEmoji: String,
    deletedAt: Long,
    deletedBy: String?,
    onBackToGroups: () -> Unit,
) {
    val groups = koinInject<GroupRepository>()
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    val gid = remember(groupId) { GroupId(groupId) }
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    var restoring by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val deleterName = members.firstOrNull { it.userId.value == deletedBy }?.displayName
    val on = shortDate(deletedAt)
    val line =
        when {
            deletedBy != null && deletedBy == userId?.value -> "You deleted this group for everyone on $on."
            !deleterName.isNullOrBlank() -> "$deleterName deleted this group for everyone on $on."
            else -> "This group was deleted for everyone on $on."
        }

    GroupDeletedScreen(
        groupName = groupName,
        groupEmoji = groupEmoji,
        deletedByLine = line,
        daysLeft = RecentlyDeleted.daysLeft(deletedAt, Clock.System.nowEpochMillis()),
        restoring = restoring,
        error = error,
        onRestore = {
            val me = userId ?: return@GroupDeletedScreen
            if (restoring) return@GroupDeletedScreen
            restoring = true
            error = null
            scope.launch {
                // On success the tombstone clears, GroupHomeScreen's flow re-emits, and this gate simply
                // stops being rendered. No navigation needed.
                if (groups.restoreGroup(gid, me) is AppResult.Err) {
                    error = "Couldn't restore this group. Please try again."
                }
                restoring = false
            }
        },
        onBackToGroups = onBackToGroups,
    )
}

/**
 * The FX provider's currency list is effectively static (fetched once, cached locally by the repository),
 * so it loads here and the DI-free screens just take a list. Starts on the built-in fallback so a picker
 * is never empty on a cold offline launch.
 */
@Composable
internal fun rememberFxCurrencies(): List<CurrencyInfo> {
    val fx = koinInject<FxRepository>()
    var currencies by remember { mutableStateOf(FxCurrencyDefaults.fallback) }
    LaunchedEffect(Unit) { currencies = FxCurrencyDefaults.withAppCurrencies(fx.currencies()) }
    return currencies
}

@Composable
fun NewGroupRoute(
    onDismiss: () -> Unit,
    onCreated: (String) -> Unit,
) {
    val groups = koinInject<GroupRepository>()
    val auth = koinInject<AuthSession>()
    val profiles = koinInject<ProfileRepository>()
    val scope = rememberCoroutineScope()
    val currencies = rememberFxCurrencies()
    // New groups start in the creator's own currency; they can still change it on this screen.
    val profile by profiles.observeProfile().collectAsStateWithLifecycle(null)
    val storage = koinInject<SecureStorage>()
    val recentEmojis by rememberRecentEmojis(storage)
    val creation = remember { GroupCreation() }
    var creationFailed by remember { mutableStateOf(false) }
    if (creationFailed) {
        SaveIssue("Couldn't create this group", "Check your sign-in and try again. Your group details are still here.") {
            creationFailed = false
        }
    }
    NewGroupSheet(
        onDismiss = onDismiss,
        currencies = currencies,
        initialCurrency = profile?.baseCurrency ?: "USD",
        recentEmojis = recentEmojis,
        onCreate = { name, emoji, baseCurrency, emojiDraft ->
            val uid = auth.currentUserId.value
            if (uid == null) {
                creationFailed = true
                return@NewGroupSheet
            }
            scope.launch {
                val input = NewGroup(name = name, baseCurrency = baseCurrency, creatorUserId = uid, emoji = emoji)
                when (val result = creation.submit { groups.createGroup(input) }) {
                    null -> Unit
                    is AppResult.Err -> creationFailed = true
                    is AppResult.Ok -> {
                        val id = result.value.id.value
                        // Preferences must never turn a committed group into a failed Create.
                        try {
                            storage.recordRecentEmojis(emojiDraft)
                        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // The group and admin membership are already in Room.
                        }
                        onCreated(id)
                    }
                }
            }
        },
    )
}

/**
 * Manual "Join a friend's group" sheet. An invite goes to the resolving [Route.Join]. A bill link does what
 * tapping it does: a one-time split joins here, and a group's bill opens its web page, because that link is
 * claim-only and must not grant membership (WEB_CLAIM_SPEC.md §2.9).
 */
@Composable
fun JoinByLinkRoute(
    onDismiss: () -> Unit,
    onResolved: (token: String) -> Unit,
) {
    val groups = koinInject<GroupRepository>()
    val opener = koinInject<UrlOpener>()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    JoinByLinkSheet(
        onDismiss = onDismiss,
        onSubmit = onResolved,
        onSubmitBill = { token ->
            busy = true
            notice = null
            scope.launch {
                val split = groups.findQuickSplitByBillToken(token)
                busy = false
                if (split != null) {
                    onResolved(split.inviteToken)
                } else {
                    notice =
                        if (opener.open(billWebPageUrl(token))) {
                            "That link is for one bill, so it opened in your browser. To join the group here, ask for its invite link."
                        } else {
                            "Couldn't open the link. Try again."
                        }
                }
            }
        },
        busy = busy,
        notice = notice,
        onEdit = { notice = null },
    )
}

/** Lives above the destinations so pushing a group and coming back never restarts the check. */
internal class AccountEntry(val userId: UserId?) {
    var result by mutableStateOf<AppResult<AccountStatus>?>(null)
    var successShown by mutableStateOf(false)
    val destination get() = result?.destination()
}

internal enum class AccountDestination { Retry, PendingDeletion, Setup, Home }

internal fun AppResult<AccountStatus>.destination(): AccountDestination = when (this) {
    is AppResult.Err -> AccountDestination.Retry
    is AppResult.Ok -> when {
        value.pendingDeletionAt != null -> AccountDestination.PendingDeletion
        value.needsOnboarding -> AccountDestination.Setup
        else -> AccountDestination.Home
    }
}

@Composable
internal fun rememberAccountEntry(auth: AuthSession): AccountEntry {
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val account = remember(userId) { AccountEntry(userId) }
    LaunchedEffect(account, account.result == null) {
        if (userId != null && account.result == null) {
            account.result = auth.savedAccountStatus()?.let { AppResult.Ok(it) } ?: auth.accountStatus()
        }
    }
    // A saved account is already on Home. Only a pending deletion found on the server takes it away.
    LaunchedEffect(account) {
        if (userId != null && auth.savedAccountStatus() != null) {
            (auth.accountStatus() as? AppResult.Ok)?.let { if (it.value.pendingDeletionAt != null) account.result = it }
        }
    }
    return account
}

@Composable
internal fun AccountGateRoute(account: AccountEntry, onSignedOut: () -> Unit) {
    val auth = koinInject<AuthSession>()
    val signOut = rememberSignOutFlow(auth, onSignedOut)
    val scope = rememberCoroutineScope()
    var cancelling by remember(account) { mutableStateOf(false) }
    var error by remember(account) { mutableStateOf<String?>(null) }
    val status = (account.result as? AppResult.Ok)?.value
    val purgeAt = status?.pendingDeletionAt
    when {
        signOut.inProgress -> AccountProgressScreen()
        purgeAt != null -> PendingDeletionScreen(
            purgeAtMillis = purgeAt,
            cancelling = cancelling,
            error = error,
            onCancelDeletion = {
                if (!cancelling) {
                    cancelling = true
                    error = null
                    scope.launch {
                        when (auth.cancelAccountDeletion()) {
                            is AppResult.Ok -> account.result = AppResult.Ok(status.copy(pendingDeletionAt = null))
                            is AppResult.Err -> error = "Couldn't cancel deletion. Check your connection and try again."
                        }
                        cancelling = false
                    }
                }
            },
            onSignOut = signOut::start,
        )
        account.destination == AccountDestination.Retry -> AccountProgressScreen(
            onRetry = { account.result = null },
            onSignOut = signOut::start,
        )
        else -> AccountProgressScreen()
    }
    signOut.Dialog()
}

@Composable
fun ProfileRoute(
    onBack: () -> Unit,
    onSignedOut: () -> Unit,
    onSignIn: () -> Unit,
    onEditPaymentApps: () -> Unit,
    onSendFeedback: () -> Unit = {},
    onBlockedPeople: () -> Unit = {},
) {
    val auth = koinInject<AuthSession>()
    val profiles = koinInject<ProfileRepository>()
    val urlOpener = koinInject<UrlOpener>()
    val notificationPermission = koinInject<NotificationPermission>()
    // Bound only when Supabase is configured, so this is also the answer to "is there anywhere for a
    // ticket to go". Resolved through the Koin scope rather than koinInject, which throws when unbound.
    val koin = getKoin()
    val canSubmitFeedback = remember(koin) { koin.getOrNull<FeedbackSubmitter>() != null }
    val scope = rememberCoroutineScope()
    val profile by profiles.observeProfile().collectAsStateWithLifecycle(null)
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val handles = profile?.paymentHandles ?: emptyMap()
    var notifStatus by remember { mutableStateOf(NotificationPermissionStatus.NotDetermined) }
    var deleteAccountError by remember { mutableStateOf<String?>(null) }
    val signOutFlow = rememberSignOutFlow(auth, onSignedOut)
    val notifGate = rememberNotificationPermissionGate()
    val foreground = koinInject<AppForeground>()
    val aiConsent = koinInject<AiReceiptConsent>()
    val aiChoice by aiConsent.choice.collectAsStateWithLifecycle()
    LaunchedEffect(aiConsent) { aiConsent.load() }
    val analyticsConsent = koinInject<AnalyticsConsent>()
    val analyticsState by analyticsConsent.state.collectAsStateWithLifecycle()
    // Re-read on every return to the app: the grant can change in system settings while we're away.
    LaunchedEffect(Unit) { foreground.state.collect { if (it) notifStatus = notificationPermission.status() } }
    // A pref only means something if the OS will actually show the notification. Rows created before the
    // default flipped to off still say "on" for people who never granted, so gate the display on the grant
    // instead of trusting the stored value.
    val osAllowsNotifications =
        notifStatus == NotificationPermissionStatus.Granted || notifStatus == NotificationPermissionStatus.NotApplicable
    val shownNotifications = if (osAllowsNotifications) profile?.notifications ?: NotificationPrefs() else NotificationPrefs()

    ProfileScreen(
        displayName = profile?.displayName ?: "You",
        email = profile?.email ?: "",
        baseCurrency = profile?.baseCurrency ?: "USD",
        currencies = rememberFxCurrencies(),
        onChangeBaseCurrency = { code -> scope.launch { profiles.updateBaseCurrency(code) } },
        paymentAppsSummary = paymentAppsSummary(handles),
        paymentAppsSet = handles.isNotEmpty(),
        isSignedIn = userId != null,
        onSignIn = onSignIn,
        onBack = onBack,
        onSignOut = signOutFlow::start,
        signingOut = signOutFlow.inProgress,
        onEditPaymentApps = onEditPaymentApps,
        onEditName = { name -> scope.launch { profiles.updateDisplayName(name) } },
        // The in-app form when there is a server to post to, the old mailto when there is not: the
        // offline stub build binds no FeedbackSubmitter, and a form whose Send can never do anything is
        // worse than a mail draft.
        onSendFeedback = {
            if (canSubmitFeedback) {
                onSendFeedback()
            } else {
                urlOpener.open("mailto:feedback@split-evenly.app?subject=Evenly%20feedback")
            }
        },
        onBlockedPeople = onBlockedPeople,
        onPrivacy = { urlOpener.open("https://split-evenly.app/privacy") },
        onTerms = { urlOpener.open("https://split-evenly.app/terms") },
        notifications = shownNotifications,
        onNotificationsChange = { prefs ->
            // Diff against what the user SEES, not what is stored: a stored "on" without an OS grant shows
            // as off, and tapping it must reach the permission prompt rather than look like a no-op.
            val current = shownNotifications
            val turnedOn = (prefs.newExpenses && !current.newExpenses) || (prefs.payments && !current.payments)
            // Turning one ON goes through the gate: explain, then the OS prompt, or the way back to
            // system settings after a refusal. Refused or dismissed, the stored pref is left as it was.
            val save = {
                scope.launch { profiles.updateNotificationPrefs(prefs) }
                Unit
            }
            if (turnedOn) {
                notifGate.turnOn {
                    scope.launch { notifStatus = notificationPermission.status() }
                    save()
                }
            } else {
                save()
            }
        },
        themeMode = profile?.themeMode ?: ThemeMode.System,
        onThemeModeChange = { mode -> scope.launch { profiles.updateThemeMode(mode) } },
        analyticsEnabled = analyticsState.enabled,
        onAnalyticsChange = analyticsConsent::set,
        aiReceiptsAllowed = aiChoice == true,
        onAiReceiptsChange = { scope.launch { aiConsent.set(it) } },
        onDeleteAccount = {
            scope.launch {
                when (val result = auth.requestAccountDeletion()) {
                    is AppResult.Ok -> onSignedOut()
                    is AppResult.Err -> deleteAccountError = "Couldn't start account deletion. Check your connection and try again."
                }
            }
        },
        deleteAccountError = deleteAccountError,
    )
    signOutFlow.Dialog()
    NotificationPermissionGateHost(notifGate)
}

/** Payment-handles editor, wired: streams the current account's handles and saves edits in place. */
@Composable
fun PaymentHandlesRoute(onBack: () -> Unit) {
    val profiles = koinInject<ProfileRepository>()
    val scope = rememberCoroutineScope()
    val profile by profiles.observeProfile().collectAsStateWithLifecycle(null)
    PaymentHandlesScreen(
        initial = profile?.paymentHandles ?: emptyMap(),
        initialPreferred = profile?.preferredPaymentApp,
        onBack = onBack,
        onSave = { handles, preferred ->
            scope.launch {
                profiles.updatePaymentHandles(handles)
                profiles.updatePreferredPaymentApp(preferred)
                onBack()
            }
        },
    )
}

/** "Venmo +2" / "Not set" — the Profile row preview of how many payment apps are configured. */
private fun paymentAppsSummary(handles: Map<PaymentApp, String>): String {
    if (handles.isEmpty()) return "Not set"
    val first = handles.keys.first().appLabel
    val extra = handles.size - 1
    return if (extra > 0) "$first +$extra" else first
}
