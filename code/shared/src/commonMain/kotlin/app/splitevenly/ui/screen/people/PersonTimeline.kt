package app.splitevenly.ui.screen.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.splitevenly.core.time.localIsoDate
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvDivider
import app.splitevenly.ui.components.EvProgress
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.screen.settle.PaymentUi
import app.splitevenly.ui.screen.settle.extraNote
import app.splitevenly.ui.theme.EvenlyTheme

/** One row of a person's timeline: an expense between the two of you, or a payment that cleared some. */
sealed interface TimelineRow {
    /** ISO day, what the timeline sorts and groups by. */
    val day: String
    val key: String

    data class Expense(
        val expense: PersonExpense,
    ) : TimelineRow {
        override val day: String = expense.expenseDate
        override val key: String = (if (expense.youOwe) "o-" else "e-") + expense.groupId + expense.expenseId
    }

    data class Payment(
        val payment: PaymentUi,
    ) : TimelineRow {
        override val day: String = localIsoDate(payment.settledAt)
        override val key: String = "p-" + payment.id
    }
}

/** [expenses] and [payments] by month, newest first. A payment sits above the expenses of the day it was made. */
fun personTimeline(
    expenses: List<PersonExpense>,
    payments: List<PaymentUi> = emptyList(),
): Map<String, List<TimelineRow>> =
    (payments.map { TimelineRow.Payment(it) } + expenses.map { TimelineRow.Expense(it) })
        .sortedWith(
            compareByDescending<TimelineRow> { isoDate(it.day) }
                .thenBy { it is TimelineRow.Expense }
                .thenByDescending { (it as? TimelineRow.Payment)?.payment?.settledAt ?: 0L }
                .thenBy { it.key },
        ).groupBy { monthLabel(it.day) }

@Composable
internal fun DayColumn(iso: String) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Column(Modifier.width(34.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(dayOfMonth(iso), style = t.rowTitle)
        Text(monthShort(iso), style = t.micro.copy(color = c.ink3))
    }
}

/** "Dec 15" from an ISO day. */
internal fun shortDay(iso: String): String = "${monthShort(iso)} ${dayOfMonth(iso)}".trim()

/** Length of the "yyyy-MM-dd" prefix of an ISO timestamp. */
private const val ISO_DATE_LENGTH = 10

private fun isoDate(iso: String): String = iso.take(ISO_DATE_LENGTH)

/** "5" from "2026-12-05...". */
private fun dayOfMonth(iso: String): String = isoDate(iso).takeLast(2).trimStart('0')

/** "$30.00 of $60.00 paid" while part of an open share is paid back; null before any of it is. */
internal fun partPaidText(e: PersonExpense): String? =
    if (e.paid || e.paidBackSubunits <= 0L) {
        null
    } else {
        "${moneySubunits(e.paidBackSubunits, e.currency)} of ${moneySubunits(e.owedSubunits, e.currency)} paid"
    }

/** The one total over "Still owed", only when every open share runs the same way in one currency. */
internal fun stillOwedTotal(open: List<PersonExpense>): PersonExpense? {
    val first = open.firstOrNull()
    if (first == null || open.any { it.currency != first.currency || it.youOwe != first.youOwe }) return null
    return first.copy(amountSubunits = open.sumOf { it.amountSubunits })
}

private fun whereText(
    e: PersonExpense,
    showGroup: Boolean,
): String? =
    if (!showGroup) {
        null
    } else if (e.isQuick) {
        "One-time"
    } else {
        e.groupName
    }

/** Expenses as rows in one card, a hairline between each. */
@Composable
internal fun ExpenseListCard(
    expenses: List<PersonExpense>,
    row: @Composable (PersonExpense) -> Unit,
) {
    EvCard {
        expenses.forEachIndexed { i, e ->
            if (i > 0) EvDivider()
            row(e)
        }
    }
}

/**
 * A share still owed: what is left on the right, and a bar under the name once part of it is paid back. The name
 * wraps rather than clips, and the day and amount stay centred on the whole row.
 */
@Composable
internal fun OpenExpenseRow(
    e: PersonExpense,
    showGroup: Boolean,
    /** "≈ $1,500.26" when the page shows another currency. */
    approx: String? = null,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DayColumn(e.expenseDate)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title, style = t.rowTitle)
            val meta =
                listOfNotNull(
                    whereText(e, showGroup),
                    e.alias?.let { "as ${capitalizeName(it)}" },
                )
            if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = t.caption.copy(color = c.ink3))
            partPaidText(e)?.let { part ->
                Text(part, style = t.caption.copy(color = c.ink3))
                Spacer(Modifier.height(6.dp))
                EvProgress(
                    (e.paidBackSubunits.toFloat() / e.owedSubunits).coerceIn(0f, 1f),
                    Modifier.fillMaxWidth(),
                    // Colored by direction like the amount: green when they owe you, blue when you owe them.
                    fill = if (e.youOwe) c.owe else c.settled,
                    track = if (e.youOwe) c.blueTint2 else c.settledTint2,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                moneySubunits(e.amountSubunits, e.currency),
                style = t.rowValue.copy(color = if (e.youOwe) c.owe else c.settled, fontWeight = FontWeight.Bold),
            )
            approx?.let { Text(it, style = t.caption.copy(color = c.ink3)) }
        }
    }
}

/** A share paid back in full: a tick, the name, its day, and the share greyed. */
@Composable
internal fun PaidExpenseRow(
    e: PersonExpense,
    showGroup: Boolean,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(c.settledTint), contentAlignment = Alignment.Center) {
            EvIcon(EvIcons.Check, size = 14.dp, tint = c.settled)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title, style = t.rowTitle)
            Text(
                listOfNotNull(shortDay(e.expenseDate), whereText(e, showGroup), e.alias?.let { "as ${capitalizeName(it)}" })
                    .joinToString(" · "),
                style = t.caption.copy(color = c.ink3),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(moneySubunits(e.amountSubunits, e.currency), style = t.rowValue.copy(color = c.ink3))
    }
}

/** A payment on the timeline. Tapping it opens the same change sheet as every payments list. */
@Composable
internal fun TimelinePaymentRow(
    p: PaymentUi,
    onOpen: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    EvCard(padded = true, onClick = if (p.canEdit) onOpen else null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DayColumn(localIsoDate(p.settledAt))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(p.title, style = t.rowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(p.extraNote(p.currency) ?: "Payment", p.app).joinToString(" · "),
                    style = t.caption.copy(color = c.ink3),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(moneySubunits(p.amountSubunits, p.currency), style = t.rowValue.copy(fontWeight = FontWeight.Bold))
            if (p.canEdit) {
                Spacer(Modifier.width(6.dp))
                EvIcon(EvIcons.ChevR, size = 16.dp, tint = c.ink3)
            }
        }
    }
}

/** A section's total in a pill tinted to its direction, so it reads as the sum and not one more row. */
@Composable
internal fun TotalChip(total: PersonExpense) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val ink = if (total.youOwe) c.owe else c.settled
    val fill = if (total.youOwe) c.blueTint else c.settledTint
    val edge = if (total.youOwe) c.blueTint2 else c.settledTint2
    val shape = RoundedCornerShape(99.dp)
    Text(
        moneySubunits(total.amountSubunits, total.currency),
        style = t.rowValue.copy(color = ink, fontWeight = FontWeight.ExtraBold),
        modifier = Modifier.background(fill, shape).border(1.dp, edge, shape).padding(horizontal = 12.dp, vertical = 5.dp),
    )
}
