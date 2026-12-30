package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.time.todayUtc
import app.splitevenly.data.fx.DisplayCurrencyStore
import app.splitevenly.domain.fx.CombinedBalance
import app.splitevenly.domain.fx.combineBalance
import app.splitevenly.domain.fx.displayCurrencyFor
import app.splitevenly.domain.people.GroupLabel
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.key
import app.splitevenly.domain.repository.FxRepository
import app.splitevenly.domain.repository.ProfileRepository
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Balances in one currency. [byPerson] is keyed by `Person.key`; [currency] is what the list as a whole shows in,
 * null until the rates are read. A screen treats a missing person as "show per currency", so nothing is ever blank.
 */
internal data class ShownBalances(
    val currency: String? = null,
    val byPerson: Map<String, CombinedBalance> = emptyMap(),
)

/** Where [scope]'s list currency lives in [DisplayCurrencyStore], next to the per-person picks. */
internal fun listCurrencyKey(scope: PeopleScope): String = "list:${scope.key()}"

/** Every currency money is open in between the viewer and [people]. */
internal fun currenciesIn(people: List<Person>): List<String> =
    people.flatMap { it.totals.keys + it.youOweTotals.keys }.distinct().sorted()

/**
 * The one currency every row and both totals of a People list show in: last picked for [scope], else the group's,
 * else the only currency in use, else the viewer's base currency (USD unless they changed it). One per list, so the totals are the rows added up.
 */
internal fun listCurrencyFor(
    people: List<Person>,
    choices: Map<String, String>,
    scope: PeopleScope,
    labels: Map<String, GroupLabel>,
    fallback: String,
): String {
    val group = (scope as? PeopleScope.Group)?.let { labels[it.groupId]?.currency }
    return displayCurrencyFor(choices[listCurrencyKey(scope)], group?.let(::listOf) ?: currenciesIn(people), fallback)
}

/** The currencies a person's balance is made of, for the "Used with" part of the picker. */
internal fun currenciesOf(
    person: Person,
    labels: Map<String, GroupLabel>,
): List<String> =
    (person.totals.keys + person.youOweTotals.keys + person.groupIds.mapNotNull { labels[it]?.currency }).distinct().sorted()

/**
 * [people]'s balances (everyone with money open in [scope]) at today's rate, all in the list's currency. With
 * [only], just that person, in the currency picked on their page when there is one: their page otherwise opens in
 * the currency of the row that was tapped.
 */
@OptIn(ExperimentalTime::class)
@Composable
internal fun rememberShownBalances(
    people: List<Person>,
    scope: PeopleScope,
    labels: Map<String, GroupLabel>,
    only: Person? = null,
): ShownBalances {
    val store = koinInject<DisplayCurrencyStore>()
    val fx = koinInject<FxRepository>()
    val profiles = koinInject<ProfileRepository>()
    LaunchedEffect(store) { store.load() }
    val choices by store.choices.collectAsStateWithLifecycle()
    val profile by profiles.observeProfile().collectAsStateWithLifecycle(null)
    val fallback = profile?.baseCurrency ?: "USD"
    val shown by produceState(ShownBalances(), people, choices, labels, scope, fallback, only) {
        val rows = (only?.let(::listOf) ?: people).filter { it.totals.isNotEmpty() || it.youOweTotals.isNotEmpty() }
        val target = only?.let { choices[it.key] } ?: listCurrencyFor(people, choices, scope, labels, fallback)
        val rates = fx.ratesTo(target, currenciesIn(rows), Clock.System.todayUtc())
        value = ShownBalances(target, rows.associate { it.key to combineBalance(it.totals, it.youOweTotals, target, rates) })
    }
    return shown
}
