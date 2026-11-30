package app.splitevenly.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.group.BillPeople
import app.splitevenly.domain.group.DismissKind
import app.splitevenly.domain.group.groupSuggestions
import app.splitevenly.domain.group.identityPlan
import app.splitevenly.domain.group.peopleOf
import app.splitevenly.domain.group.personKeys
import app.splitevenly.domain.group.sectionBills
import app.splitevenly.domain.repository.MakeGroupRepository
import app.splitevenly.domain.repository.RegroupResult
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.screen.group.SplitBackRow
import app.splitevenly.ui.screen.group.SplitBackSheet
import app.splitevenly.ui.screen.home.MakeGroupCardUi
import app.splitevenly.ui.screen.makegroup.MakeGroupNameScreen
import app.splitevenly.ui.screen.makegroup.MakeGroupPickScreen
import app.splitevenly.ui.screen.makegroup.MovingBillUi
import app.splitevenly.ui.screen.makegroup.PickBillUi
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 3.5 and 3.6 of make-a-group, one route with two steps: the picks must survive going back from the name
 * step, and a second route would need a shared ViewModel just to carry them.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MakeGroupRoute(
    anchorGroupId: String,
    preselect: String,
    onBack: () -> Unit,
    onOpenGroup: (groupId: String) -> Unit,
) {
    val repo = koinInject<MakeGroupRepository>()
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    val me = auth.currentUserId.collectAsStateWithLifecycle().value
    val allBills by remember(me) { me?.let { repo.observeBills(it) } ?: flowOf(null) }.collectAsStateWithLifecycle(null)
    val links by remember(me) { me?.let { repo.observeLinks(it) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())

    var naming by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var name by rememberSaveable { mutableStateOf<String?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var existing by remember { mutableStateOf<String?>(null) }

    val bills = allBills?.filter { it.isOneTime }
    val anchor = bills?.firstOrNull { it.groupId == anchorGroupId }
    if (me == null || bills == null || anchor == null) {
        // Never render nothing while the bills load (ui/AGENTS.md): the window would show through.
        Box(Modifier.fillMaxSize().background(EvenlyTheme.colors.page))
        return
    }
    val keys = remember(bills, links) { personKeys(bills, links) }
    val sections = remember(anchor, bills, keys) { sectionBills(anchor, bills, me.value, keys) }
    val preGroups = preselect.split(",").filter(String::isNotEmpty).toSet()
    val selected =
        (
            picked ?: (
                listOf(anchor.expenseId) + sections.same.map { it.expenseId } +
                    bills.filter { it.groupId in preGroups }.map { it.expenseId }
            ).distinct()
        ).toSet()

    fun nameOf(key: String): String =
        bills
            .asSequence()
            .flatMap { it.people }
            .firstOrNull { keys[it.userId] == key }
            ?.name
            ?.takeIf(String::isNotBlank) ?: "?"

    fun others(bill: BillPeople): String = peopleOf(bill, me.value, keys).map(::nameOf).sorted().joinToString(", ")

    val chosen = bills.filter { it.expenseId in selected }.sortedBy { it.createdAt }
    val everyone =
        chosen
            .flatMap { peopleOf(it, me.value, keys) }
            .distinct()
            .map(::nameOf)
            .sorted()

    if (!naming) {
        MakeGroupPickScreen(
            same = listOf(anchor).plus(sections.same).map { PickBillUi(it.expenseId, it.title, others(it)) },
            some = sections.some.map { PickBillUi(it.expenseId, it.title, others(it)) },
            other = sections.other.map { PickBillUi(it.expenseId, it.title, others(it)) },
            selected = selected,
            onToggle = { id ->
                picked = (if (id in selected) selected - id else selected + id).toList()
                hint = null
            },
            onBack = onBack,
            onNext = {
                if (selected.isEmpty()) {
                    hint = "Tick at least one bill."
                } else {
                    if (name == null) name = defaultGroupName(everyone)
                    naming = true
                }
            },
            hint = hint,
        )
        return
    }

    BackHandler(enabled = !busy) { naming = false }
    MakeGroupNameScreen(
        name = name.orEmpty(),
        onNameChange = {
            name = it.take(80)
            error = null
        },
        people = (listOf("you") + everyone).joinToString(", "),
        bills = chosen.map { MovingBillUi(it.title, moneySubunits(it.amountSubunits, it.currency)) },
        busy = busy,
        error = error,
        onBack = { if (!busy) naming = false },
        onOpenExisting = existing?.let { id -> { onOpenGroup(id) } },
        onCreate = {
            val groupName = name.orEmpty().trim()
            if (groupName.isEmpty()) {
                error = "Give the group a name."
                return@MakeGroupNameScreen
            }
            busy = true
            error = null
            scope.launch {
                val folds = runCatching { identityPlan(chosen, me.value, keys) }.getOrNull()
                val result =
                    if (folds == null) {
                        RegroupResult.Refused("FOLD_COLLISION")
                    } else {
                        repo.makeGroup(me, groupName, GROUP_EMOJI, chosen.first().currency, chosen, folds)
                    }
                busy = false
                when (result) {
                    is RegroupResult.Done -> {
                        onOpenGroup(result.groupId.value)
                    }

                    is RegroupResult.AlreadyMoved -> {
                        existing = result.groupId.value
                        error = "Someone already moved one of these bills into a group."
                    }

                    RegroupResult.Offline -> {
                        error = "This needs a connection. Try again when you're online."
                    }

                    RegroupResult.AwaitingSync -> {
                        error = "Your bills moved. Try again to load the updated group."
                    }

                    is RegroupResult.Refused -> {
                        error =
                            if (result.code == "PAID_ITEMIZED") {
                                "A bill with item payments must stay where it is."
                            } else {
                                "Couldn't make the group. Try again."
                            }
                    }

                    else -> {
                        error = "Couldn't make the group. Try again."
                    }
                }
            }
        },
    )
}

private const val GROUP_EMOJI = "👥"

/** "Bob & Tom", "Bob, Tom & Henry", "Bob, Tom & 2 others". */
internal fun defaultGroupName(names: List<String>): String =
    when {
        names.isEmpty() -> "One-time bills"
        names.size == 1 -> names[0]
        names.size <= 3 -> names.dropLast(1).joinToString(", ") + " & " + names.last()
        else -> names.take(2).joinToString(", ") + " & ${names.size - 2} others"
    }

/**
 * "Back to one-time bills" above a group's expenses, wired (§2.7). Shows only while the group was made
 * from one-time bills and has not been used as a group; after the undo the group is gone, so [onDone]
 * leaves it.
 */
@Composable
fun SplitBackBanner(
    groupId: String,
    onDone: () -> Unit,
) {
    val repo = koinInject<MakeGroupRepository>()
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    val me = auth.currentUserId.collectAsStateWithLifecycle().value
    val gid = remember(groupId) { GroupId(groupId) }
    val available by remember(gid) { repo.observeCanSplitBack(gid) }.collectAsStateWithLifecycle(false)
    val moved by remember(me) { me?.let { repo.observeBills(it) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    var confirming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    if (!available || me == null) return
    SplitBackRow(
        billCount = moved.count { it.groupId == groupId }.coerceAtLeast(1),
        busy = busy,
        error = error,
        onClick = { confirming = true },
    )
    if (confirming) {
        SplitBackSheet(
            onConfirm = {
                confirming = false
                busy = true
                error = null
                scope.launch {
                    val result = repo.splitBack(me, gid)
                    busy = false
                    when (result) {
                        is RegroupResult.Done -> onDone()
                        RegroupResult.InUse -> error = "This group has been used, so its bills stay here."
                        RegroupResult.Offline -> error = "This needs a connection. Try again when you're online."
                        RegroupResult.AwaitingSync -> error = "Your bills moved back. Try again to load them."
                        else -> error = "Couldn't move the bills back. Try again."
                    }
                }
            },
            onDismiss = { confirming = false },
        )
    }
}

/** The Home suggestion (3.1) with what its three buttons do. */
class MakeGroupSuggestion(
    val card: MakeGroupCardUi,
    val anchorGroupId: String,
    val preselect: String,
    val notNow: () -> Unit,
    val never: () -> Unit,
)

/** The strongest current suggestion for [me], or null: two or more one-time bills with exactly the same people. */
@Composable
fun rememberMakeGroupSuggestion(me: UserId?): MakeGroupSuggestion? {
    val repo = koinInject<MakeGroupRepository>()
    val scope = rememberCoroutineScope()
    val bills by remember(me) { me?.let { repo.observeBills(it) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val links by remember(me) { me?.let { repo.observeLinks(it) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val dismissals by remember(me) { me?.let { repo.observeDismissals(it) } ?: flowOf(emptyList()) }
        .collectAsStateWithLifecycle(emptyList())
    if (me == null) return null
    val oneTime = remember(bills) { bills.filter { it.isOneTime } }
    val keys = remember(oneTime, links) { personKeys(oneTime, links) }
    val top = remember(oneTime, keys, dismissals) { groupSuggestions(oneTime, me.value, keys, dismissals).firstOrNull() } ?: return null
    val names =
        top.people
            .map { key ->
                oneTime
                    .asSequence()
                    .flatMap { it.people }
                    .firstOrNull { keys[it.userId] == key }
                    ?.name ?: "?"
            }.sorted()
    val billIds = top.bills.map { it.expenseId }.toSet()

    fun dismiss(kind: DismissKind) {
        scope.launch { repo.dismiss(me, top.key, kind, billIds) }
    }
    return MakeGroupSuggestion(
        card = MakeGroupCardUi(names, top.bills.size),
        anchorGroupId = top.bills.first().groupId,
        preselect = top.bills.joinToString(",") { it.groupId },
        notNow = { dismiss(DismissKind.NOT_NOW) },
        never = { dismiss(DismissKind.NEVER) },
    )
}
