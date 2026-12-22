package app.splitevenly.data.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.log.Log
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.core.time.todayUtc
import app.splitevenly.data.db.dao.FxCurrencyDao
import app.splitevenly.data.db.dao.FxRateDao
import app.splitevenly.data.fx.BakedFxSnapshot
import app.splitevenly.data.db.entity.FxRateEntity
import app.splitevenly.data.remote.fx.FxRateFetcher
import app.splitevenly.domain.fx.CurrencyInfo
import app.splitevenly.domain.fx.CurrencyNames
import app.splitevenly.domain.fx.FxResult
import app.splitevenly.domain.repository.FxRepository
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * [FxRepository] over Room (`fx_rates` / `fx_baked`), the rates shipped in the app ([BakedFxSnapshot]) and a
 * [FxRateFetcher]. Each currency resolves to its newest fetched rate on or before the date asked, else the
 * shipped one; the once-per-day cold-start refresh follows 03 §6.1 / 04 §5.2. All rates are `USD → quote`;
 * cross-pairs route via USD. Old rates are used without warning (owner call, 2026-12-22).
 */
@OptIn(ExperimentalTime::class)
class FxRepositoryImpl(
    private val fxRateDao: FxRateDao,
    private val fxCurrencyDao: FxCurrencyDao,
    private val fetcher: FxRateFetcher,
    private val clock: Clock = Clock.System,
    private val shippedRates: Map<String, Double> = BakedFxSnapshot.ratesPerUsd,
    private val shippedDate: String = BakedFxSnapshot.DATE,
) : FxRepository {

    override suspend fun rate(from: String, to: String, asOf: String): FxResult {
        if (from == to) return FxResult.Same
        val today = clock.todayUtc()
        // Each side resolves on its own: today's fetched rate when there is one, else the shipped one.
        val fromLeg = liveLeg(from, asOf) ?: bakedLeg(from) ?: return FxResult.Unavailable
        val toLeg = liveLeg(to, asOf) ?: bakedLeg(to) ?: return FxResult.Unavailable
        val rate = toLeg.perUsd / fromLeg.perUsd
        val usedDate = newestDate(fromLeg.date, toLeg.date) ?: today
        val stale = isStale(newestDate(fromLeg.date, toLeg.date), today)
        return if (fromLeg.live && toLeg.live) {
            FxResult.Live(rate = rate, asOfDate = usedDate, stale = stale)
        } else {
            FxResult.Baked(rate = rate, snapshotDate = usedDate, stale = stale)
        }
    }

    override suspend fun refreshIfStale(): AppResult<Unit> {
        val today = clock.todayUtc()
        val newest = fxRateDao.maxRateDate()
        if (newest != null && newest >= today) return AppResult.Ok(Unit) // already have today's rates

        val snapshot = when (val result = fetcher.fetchLatest()) {
            is AppResult.Ok -> result.value
            is AppResult.Err -> {
                Log.w("FX refresh skipped (best-effort); using cached/baked rates") // 03 §6.1/§6.4
                return AppResult.Ok(Unit)
            }
        }

        val fetchedAt = clock.nowEpochMillis()
        val rows = buildList {
            // Frankfurter omits the base from `rates`; store USD→USD=1.0 so USD legs resolve uniformly.
            add(FxRateEntity(rateDate = snapshot.rateDate, quoteCurrency = USD, ratePerUsd = 1.0, fetchedAt = fetchedAt))
            for ((ccy, perUsd) in snapshot.ratesPerUsd) {
                add(FxRateEntity(rateDate = snapshot.rateDate, quoteCurrency = ccy, ratePerUsd = perUsd, fetchedAt = fetchedAt))
            }
        }
        fxRateDao.upsertRates(rows)
        return AppResult.Ok(Unit)
    }

    override suspend fun currencies(): List<CurrencyInfo> = CurrencyNames.all

    private class Leg(val perUsd: Double, val date: String?, val live: Boolean)

    private suspend fun liveLeg(ccy: String, asOf: String): Leg? =
        if (ccy == USD) {
            Leg(1.0, null, live = true)
        } else {
            fxRateDao.latestRateRowOnOrBefore(ccy, asOf)?.let { Leg(it.ratePerUsd, it.rateDate, live = true) }
        }

    /** A `fx_baked` row (none ship today; kept so a seeded table still wins), else the rates built into the app. */
    private suspend fun bakedLeg(ccy: String): Leg? =
        fxRateDao.bakedRateRow(ccy)?.let { Leg(it.ratePerUsd, it.snapshotDate, live = false) }
            ?: shippedRates[ccy]?.let { Leg(it, shippedDate, live = false) }

    /** Newest of two ISO dates (which sort lexicographically); null legs (USD) are ignored. */
    private fun newestDate(a: String?, b: String?): String? = when {
        a == null -> b
        b == null -> a
        else -> if (a >= b) a else b
    }

    /** 03 §6.3: stale when `today - (date used) > 7 days`. A USD-only "date" (null) is never stale. */
    private fun isStale(usedDate: String?, today: String): Boolean {
        if (usedDate == null) return false
        return LocalDate.parse(usedDate).daysUntil(LocalDate.parse(today)) > STALE_DAYS
    }

    private companion object {
        const val USD = "USD"
        const val STALE_DAYS = 7
    }
}
