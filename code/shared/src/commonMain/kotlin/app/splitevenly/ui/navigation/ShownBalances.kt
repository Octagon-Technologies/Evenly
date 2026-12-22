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
import app.splitevenly.domain.repository.FxRepository
import app.splitevenly.domain.repository.ProfileRepository
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** The currency [person]'s balance shows in: last picked for them, else their group's, else the viewer's own. */
internal fun shownCurrencyFor(
    person: Person,
    choices: Map<String, String>,
    scope: PeopleScope,
    labels: Map<String, GroupLabel>,
    fallback: String,
): String {
    val groupCurrencies =
        when (scope) {
            is PeopleScope.Group -> listOfNotNull(labels[scope.groupId]?.currency)
            else -> person.groupIds.mapNotNull { labels[it]?.currency }
        }
    return displayCurrencyFor(choices[person.key], groupCurrencies, fallback)
}

/** The currencies a person's balance is made of, for the "Used with" part of the picker. */
internal fun currenciesOf(
    person: Person,
    labels: Map<String, GroupLabel>,
): List<String> =
    (person.totals.keys + person.youOweTotals.keys + person.groupIds.mapNotNull { labels[it]?.currency }).distinct().sorted()

/**
 * Each of [people]'s balances in the currency picked for them, by `Person.key`, at today's rate. Empty until
 * the rates are read; a screen treats a missing key as "show per currency", so nothing is ever blank.
 */
@OptIn(ExperimentalTime::class)
@Composable
internal fun rememberShownBalances(
    people: List<Person>,
    scope: PeopleScope,
    labels: Map<String, GroupLabel>,
): Map<String, CombinedBalance> {
    val store = koinInject<DisplayCurrencyStore>()
    val fx = koinInject<FxRepository>()
    val profiles = koinInject<ProfileRepository>()
    LaunchedEffect(store) { store.load() }
    val choices by store.choices.collectAsStateWithLifecycle()
    val profile by profiles.observeProfile().collectAsStateWithLifecycle(null)
    val fallback = profile?.baseCurrency ?: "USD"
    val shown by produceState(emptyMap<String, CombinedBalance>(), people, choices, labels, scope, fallback) {
        val today = Clock.System.todayUtc()
        val owing = people.filter { it.totals.isNotEmpty() || it.youOweTotals.isNotEmpty() }
        val targets = owing.associate { it.key to shownCurrencyFor(it, choices, scope, labels, fallback) }
        // One rate lookup per target currency, not per person.
        val ratesByTarget =
            targets.values.distinct().associateWith { target ->
                val currencies = owing.filter { targets[it.key] == target }.flatMap { it.totals.keys + it.youOweTotals.keys }
                fx.ratesTo(target, currencies, today)
            }
        value =
            owing.associate { p ->
                val target = targets.getValue(p.key)
                p.key to combineBalance(p.totals, p.youOweTotals, target, ratesByTarget[target].orEmpty())
            }
    }
    return shown
}
