package app.splitevenly.domain.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.domain.fx.CurrencyInfo
import app.splitevenly.domain.fx.FxResult
import app.splitevenly.domain.fx.rateOrNull

/**
 * Foreign-exchange rates (06 §3.1, 03 §6). Unlike the other repositories this one genuinely reaches
 * the network (open.er-api.com, no auth) and caches into Room. The lookup chain never fails loudly: it
 * degrades to the rates shipped in the app and finally to [FxResult.Unavailable] (03 §6.4).
 */
interface FxRepository {

    /**
     * Convert [from] → [to] as valued on [asOf] (an ISO-8601 date, e.g. the expense date). Uses the
     * most recent rate on or before [asOf]; the result carries the staleness signal (03 §6.3).
     */
    suspend fun rate(from: String, to: String, asOf: String): FxResult

    /**
     * Cold-start refresh (03 §6.1, 04 §5.2): if the newest cached rate predates today (UTC), fetch
     * the latest rates and upsert them. Best-effort — a network failure is swallowed and reported as
     * success-with-no-op so the caller never surfaces an error (03 §6.1/§6.4).
     */
    suspend fun refreshIfStale(): AppResult<Unit>

    /** Every currency the app can name, code -> display name. Static (it ships with the app), so never empty. */
    suspend fun currencies(): List<CurrencyInfo>

    /**
     * The rate that turns each of [currencies] into [target] on [asOf], or no entry when there is none.
     * [target] itself maps to 1.0.
     */
    suspend fun ratesTo(
        target: String,
        currencies: Collection<String>,
        asOf: String,
    ): Map<String, Double> =
        currencies.distinct().mapNotNull { c -> rate(c, target, asOf).rateOrNull()?.let { c to it } }.toMap()
}
