package app.splitevenly.ui.screen.people

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.splitevenly.core.time.localIsoDate
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.screen.settle.PaymentUi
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
        .sortedWith(compareByDescending<TimelineRow> { it.day.take(10) }.thenBy { it is TimelineRow.Expense }.thenBy { it.key })
        .groupBy { monthLabel(it.day) }

@Composable
private fun DayColumn(iso: String) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Column(Modifier.width(34.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(iso.take(10).takeLast(2).trimStart('0'), style = t.rowTitle)
        Text(monthShort(iso), style = t.micro.copy(color = c.ink3))
    }
}

/** An expense, saying which way it runs. A paid one is greyed with its amount struck through. */
@Composable
internal fun TimelineExpenseRow(
    e: PersonExpense,
    name: String,
    showGroup: Boolean,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    EvCard(padded = true, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DayColumn(e.expenseDate)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    e.title,
                    style = if (e.paid) t.rowTitle.copy(color = c.ink3) else t.rowTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val where =
                    if (!showGroup) {
                        null
                    } else if (e.isQuick) {
                        "One-time"
                    } else {
                        e.groupName
                    }
                val direction = if (e.paid) "Paid" else owesLabel(name, e.youOwe)
                Text(
                    listOfNotNull(direction, where, e.alias?.let { "as ${capitalizeName(it)}" }).joinToString(" · "),
                    style = t.caption.copy(color = c.ink3),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                moneySubunits(e.amountSubunits, e.currency),
                style =
                    if (e.paid) {
                        t.rowValue.copy(color = c.ink3, textDecoration = TextDecoration.LineThrough)
                    } else {
                        t.rowValue.copy(color = if (e.youOwe) c.owe else c.settled, fontWeight = FontWeight.Bold)
                    },
            )
        }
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
                    listOfNotNull("Payment", p.app).joinToString(" · "),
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
