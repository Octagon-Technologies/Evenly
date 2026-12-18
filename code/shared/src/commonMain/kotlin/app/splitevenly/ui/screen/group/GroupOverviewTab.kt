package app.splitevenly.ui.screen.group

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.ExpenseCategory
import app.splitevenly.ui.components.ChipVariant
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvChip
import app.splitevenly.ui.components.EvDebtRow
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSectionLabel
import app.splitevenly.ui.components.EvSegmented
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.currencySymbol
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.money
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme
import app.splitevenly.ui.theme.categoryColor
import kotlin.math.roundToInt

/**
 * 11 · Trip overview (design/src/screens-group2.jsx) + spending tracker. A Personal/Group toggle
 * drives a donut + category breakdown and a history list of cards: Personal shows your own share of
 * each expense ("what you spent on the trip"); Group shows every expense at its full amount plus the
 * group-level day/member charts and resulting balances.
 */
@Composable
fun GroupOverviewTab(
    groupEmoji: String = "🏝️",
    groupName: String = "Tulum Trip",
    personalSpend: List<CategorySpendUi> = GroupOverviewSamples.personalSpend,
    groupSpend: List<CategorySpendUi> = GroupOverviewSamples.groupSpend,
    personalHistory: List<SpendItemUi> = GroupOverviewSamples.personalHistory,
    groupHistory: List<SpendItemUi> = GroupOverviewSamples.groupHistory,
    byDay: List<Pair<String, Long>> =
        listOf(
            "Mon" to 4000L,
            "Tue" to 9600L,
            "Wed" to 13200L,
            "Thu" to 5800L,
            "Fri" to 21000L,
            "Sat" to 18000L,
            "Sun" to 6400L,
        ),
    byMember: List<Pair<String, Long>> =
        listOf("You" to 19800L, "Andrew" to 26400L, "Bob" to 14200L, "Maya" to 21000L, "Tyler" to 10000L),
    totalSubunits: Long = 91400L,
    expenseCount: Int = 14,
    perPersonSubunits: Long = 18280L,
    currencyCode: String = "USD",
    currencies: List<String> = emptyList(),
    onCurrency: (String) -> Unit = {},
    balances: List<OverviewDebt> =
        listOf(
            OverviewDebt("Bob", "You", 4200L, "USD"),
            OverviewDebt("Maya", "Andrew", 9800L, "USD"),
            OverviewDebt("Tyler", "You", 3100L, "USD"),
        ),
    onBack: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    var mode by remember { mutableStateOf("Personal") }
    val personal = mode == "Personal"
    val spend = if (personal) personalSpend else groupSpend
    val history = if (personal) personalHistory else groupHistory
    val maxD = (byDay.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(1L)
    val maxM = (byMember.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(1L)

    Column(Modifier.fillMaxSize().background(c.page)) {
        EvTopBar("Overview", navIcon = { EvIconButton(EvIcons.Back, onBack) })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // header
            EvCard(padded = true) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (groupEmoji.isNotBlank()) Text(groupEmoji, fontSize = 26.sp)
                            Text(groupName, color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                        if (currencies.size <= 1) EvChip(currencyCode, variant = ChipVariant.Ghost)
                    }
                    if (currencies.size > 1) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            currencies.forEach { code ->
                                val chosen = code == currencyCode
                                EvChip(
                                    code,
                                    modifier = Modifier.selectable(selected = chosen) { onCurrency(code) },
                                    variant = if (chosen) ChipVariant.Solid else ChipVariant.Neutral,
                                    large = true,
                                )
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatChip("Total spend", moneySubunits(totalSubunits, currencyCode), Modifier.weight(1f))
                        StatChip("Expenses", expenseCount.toString(), Modifier.weight(1f))
                        StatChip("Per person", moneySubunits(perPersonSubunits, currencyCode), Modifier.weight(1f))
                    }
                }
            }

            // Personal / Group toggle — drives the donut + breakdown + history below.
            EvSegmented(listOf("Personal", "Group"), selected = mode, onSelect = { mode = it })

            // spending donut + category breakdown
            EvCard(padded = true) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    EvSectionLabel(if (personal) "Your spending by category" else "Group spending by category", color = c.ink)
                    if (spend.isEmpty()) {
                        Text(
                            if (personal) "Nothing attributed to you yet." else "No spending yet.",
                            color = c.ink2,
                            fontSize = 13.sp,
                        )
                    } else {
                        // Option B of design/brainstorm/overview-spend-chart.html (owner, 2026-12-18): the total
                        // was drawn inside a ring too small for it, so it ran into the ring. The total is now a
                        // headline, one stacked bar shows the split, and each category gets a full-width row.
                        val totalAmt = spend.sumOf { it.amount }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(if (personal) "You spent" else "Group spent", color = c.ink2, fontSize = 14.sp)
                            Text(
                                money(totalAmt, currencySymbol(currencyCode)),
                                color = c.ink,
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = EvenlyTheme.monoFamily,
                            )
                        }
                        SpendBar(spend.map { it.color to it.fraction })
                        Column {
                            spend.forEachIndexed { i, s ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .then(if (i > 0) Modifier.topHairline(c.border) else Modifier)
                                        .padding(vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(Modifier.size(12.dp).clip(CircleShape).background(s.color))
                                    Text(
                                        s.label,
                                        color = c.ink,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text("${(s.fraction * 100).roundToInt()}%", color = c.ink2, fontSize = 15.sp)
                                    Text(
                                        money(s.amount, currencySymbol(currencyCode)),
                                        color = c.ink,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = EvenlyTheme.monoFamily,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // history list of cards (your share / full amount)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EvSectionLabel(if (personal) "Your spending" else "All expenses", color = c.ink)
                if (history.isEmpty()) {
                    Text(
                        if (personal) "You haven't spent anything on this trip yet." else "No expenses yet.",
                        color = c.ink2,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                } else {
                    history.forEach { item ->
                        EvCard(padded = true) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(c.surface),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    EvIcon(item.icon, size = 18.dp, tint = c.ink2)
                                }
                                Text(
                                    item.title,
                                    color = c.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    moneySubunits(item.amountSubunits, item.currency),
                                    color = c.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = EvenlyTheme.monoFamily,
                                )
                            }
                        }
                    }
                }
            }

            // group-level analytics — only meaningful for the whole group
            if (!personal) {
                EvCard(padded = true) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        EvSectionLabel("Spend by day")
                        Row(
                            Modifier.fillMaxWidth().height(120.dp),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            byDay.forEach { (d, v) ->
                                Column(
                                    Modifier.weight(1f).fillMaxHeight(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Bottom,
                                ) {
                                    Box(
                                        Modifier
                                            .width(
                                                22.dp,
                                            ).height(((v.toFloat() / maxD) * 96f).dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(
                                                if (v >=
                                                    maxD
                                                ) {
                                                    c.blue
                                                } else {
                                                    c.blueTint2
                                                },
                                            ),
                                    )
                                    Text(d, color = c.ink2, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                                }
                            }
                        }
                    }
                }
                EvCard(padded = true) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        EvSectionLabel("Spend by member")
                        byMember.forEach { (n, v) ->
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(n, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(56.dp))
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .height(22.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(c.surface),
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth(
                                                v.toFloat() / maxM,
                                            ).fillMaxHeight()
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(c.blue),
                                    )
                                }
                                Text(
                                    moneySubunits(v, currencyCode),
                                    color = c.ink,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = EvenlyTheme.monoFamily,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.width(56.dp),
                                )
                            }
                        }
                    }
                }
                Column {
                    EvSectionLabel("Balances in all currencies")
                    EvCard {
                        balances.forEachIndexed { i, (debtor, creditor, amountSubunits, code) ->
                            Box(if (i > 0) Modifier.topHairline(c.border) else Modifier) {
                                EvDebtRow(debtor, creditor, moneySubunits(amountSubunits, code) + " " + code)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val c = EvenlyTheme.colors
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(c.surface).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(label, color = c.ink2, fontSize = 12.sp)
        Text(
            value,
            color = c.ink,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = EvenlyTheme.monoFamily,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

internal object GroupOverviewSamples {
    val personalSpend =
        listOf(
            CategorySpendUi(categoryIcon(ExpenseCategory.LODGING), "Lodging", 84.0, 0.46f, categoryColor(ExpenseCategory.LODGING)),
            CategorySpendUi(categoryIcon(ExpenseCategory.FOOD), "Food", 53.6, 0.29f, categoryColor(ExpenseCategory.FOOD)),
            CategorySpendUi(
                categoryIcon(ExpenseCategory.ENTERTAINMENT),
                "Entertainment",
                28.4,
                0.16f,
                categoryColor(ExpenseCategory.ENTERTAINMENT),
            ),
            CategorySpendUi(categoryIcon(ExpenseCategory.TRANSPORT), "Transport", 16.8, 0.09f, categoryColor(ExpenseCategory.TRANSPORT)),
        )
    val groupSpend =
        listOf(
            CategorySpendUi(categoryIcon(ExpenseCategory.LODGING), "Lodging", 420.0, 0.46f, categoryColor(ExpenseCategory.LODGING)),
            CategorySpendUi(categoryIcon(ExpenseCategory.FOOD), "Food", 268.0, 0.29f, categoryColor(ExpenseCategory.FOOD)),
            CategorySpendUi(
                categoryIcon(ExpenseCategory.ENTERTAINMENT),
                "Entertainment",
                142.0,
                0.16f,
                categoryColor(ExpenseCategory.ENTERTAINMENT),
            ),
            CategorySpendUi(categoryIcon(ExpenseCategory.TRANSPORT), "Transport", 84.0, 0.09f, categoryColor(ExpenseCategory.TRANSPORT)),
        )
    val personalHistory =
        listOf(
            SpendItemUi("Beachfront villa", 8400L, "USD", categoryIcon(ExpenseCategory.LODGING)),
            SpendItemUi("Dinner at Hartwood", 3200L, "USD", categoryIcon(ExpenseCategory.FOOD)),
            SpendItemUi("Cenote tour", 2840L, "USD", categoryIcon(ExpenseCategory.ENTERTAINMENT)),
            SpendItemUi("Airport taxi", 1680L, "USD", categoryIcon(ExpenseCategory.TRANSPORT)),
        )
    val groupHistory =
        listOf(
            SpendItemUi("Beachfront villa", 42000L, "USD", categoryIcon(ExpenseCategory.LODGING)),
            SpendItemUi("Dinner at Hartwood", 16000L, "USD", categoryIcon(ExpenseCategory.FOOD)),
            SpendItemUi("Cenote tour", 14200L, "USD", categoryIcon(ExpenseCategory.ENTERTAINMENT)),
            SpendItemUi("Airport taxi", 8400L, "USD", categoryIcon(ExpenseCategory.TRANSPORT)),
        )
}

@Preview
@Composable
private fun GroupOverviewPreview() {
    EvenlyTheme { GroupOverviewTab() }
}

/** One rounded bar split by category, a 3dp gap between parts; a part too thin to see still gets a sliver. */
@Composable
private fun SpendBar(parts: List<Pair<Color, Float>>) {
    val total = parts.sumOf { it.second.toDouble() }.toFloat()
    if (total <= 0f) return
    Row(Modifier.fillMaxWidth().height(14.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        parts.forEach { (color, fraction) ->
            if (fraction > 0f) {
                Box(
                    Modifier
                        .weight((fraction / total).coerceAtLeast(0.02f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(4.dp))
                        .background(color),
                )
            }
        }
    }
}
