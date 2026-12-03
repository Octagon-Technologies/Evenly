package app.splitevenly.domain.people

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus

/**
 * What the People screen's group filter is set to (`docs/features/unified-balances-and-cross-group-claims.md`, D2).
 * A group's own Balances tab is People with [Group] set to that group, so every number there equals the
 * group's pairwise balance.
 */
sealed interface PeopleScope {
    fun includes(line: PeopleLine): Boolean

    data object All : PeopleScope {
        override fun includes(line: PeopleLine): Boolean = true
    }

    data class Group(
        val groupId: String,
    ) : PeopleScope {
        override fun includes(line: PeopleLine): Boolean = line.groupId == groupId
    }

    /** Every one-time split together; they are hidden one-bill groups, so listing each would flood the filter. */
    data object OneTime : PeopleScope {
        override fun includes(line: PeopleLine): Boolean = line.isQuick
    }
}

/** A stable string for this scope, for a nav argument or saved state ("all", "one", "g:<groupId>"). */
fun PeopleScope.key(): String =
    when (this) {
        PeopleScope.All -> "all"
        PeopleScope.OneTime -> "one"
        is PeopleScope.Group -> "g:$groupId"
    }

/** The scope [key] names; anything unrecognised is [PeopleScope.All]. */
fun peopleScopeOf(key: String?): PeopleScope =
    when {
        key == "one" -> PeopleScope.OneTime
        key != null && key.startsWith("g:") && key.length > 2 -> PeopleScope.Group(key.removePrefix("g:"))
        else -> PeopleScope.All
    }

/** One entry in the group filter. [name] and [emoji] are empty for [PeopleScope.All] and [PeopleScope.OneTime]. */
data class ScopeOption(
    val scope: PeopleScope,
    val name: String = "",
    val emoji: String = "",
)

/** How long a group stays in the filter after its balance with the viewer reaches zero (owner call, 2026-11-28). */
const val RECENTLY_SETTLED_DAYS = 30

/**
 * The group filter's options: All first, then every group where the viewer has money outstanding in either
 * direction or settled up within [RECENTLY_SETTLED_DAYS], by name, then One-time if any one-time split
 * qualifies. A group with nothing to show is left out so the filter never leads to an empty screen.
 *
 * [lastPaymentDays] is the ISO day of the newest payment the viewer made or received in each group: the
 * day its balance last moved toward zero, which share lines alone do not carry.
 */
fun scopeOptions(
    me: String,
    lines: List<PeopleLine>,
    today: LocalDate,
    lastPaymentDays: Map<String, String> = emptyMap(),
): List<ScopeOption> {
    val cutoff = today.minus(DatePeriod(days = RECENTLY_SETTLED_DAYS))
    val mine = lines.filter { it.debtorUserId != it.creditorUserId && (it.debtorUserId == me || it.creditorUserId == me) }
    val qualifying =
        mine
            .groupBy { it.groupId }
            .filter { (groupId, groupLines) ->
                groupLines.any { it.remainingSubunits > 0 } ||
                    lastPaymentDays[groupId]?.let(::parseDay)?.let { it >= cutoff } == true
            }.values
            .map { it.first() }
    val groups =
        qualifying
            .filter { !it.isQuick }
            .map { ScopeOption(PeopleScope.Group(it.groupId), it.groupName, it.groupEmoji) }
            .sortedWith(compareBy<ScopeOption> { it.name.lowercase() }.thenBy { (it.scope as PeopleScope.Group).groupId })
    val oneTime = if (qualifying.any { it.isQuick }) listOf(ScopeOption(PeopleScope.OneTime)) else emptyList()
    return listOf(ScopeOption(PeopleScope.All)) + groups + oneTime
}

private fun parseDay(iso: String): LocalDate? = runCatching { LocalDate.parse(iso.take(10)) }.getOrNull()
