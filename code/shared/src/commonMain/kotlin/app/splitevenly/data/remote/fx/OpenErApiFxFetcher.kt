package app.splitevenly.data.remote.fx

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.domain.fx.CurrencyNames
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * [FxRateFetcher] backed by open.er-api.com: free, no key, updated daily, about 165 currencies including
 * KES, TZS and UGX, which the ECB-backed Frankfurter never had. A 5-second timeout caps cold-start latency;
 * every failure comes back as an [AppError.Network] the caller swallows.
 */
class OpenErApiFxFetcher(
    private val client: HttpClient,
    private val baseUrl: String = "https://open.er-api.com/v6",
) : FxRateFetcher {
    @OptIn(ExperimentalTime::class)
    override suspend fun fetchLatest(base: String): AppResult<FxSnapshot> =
        call {
            val response: LatestResponse = client.get("$baseUrl/latest/$base").body()
            check(response.result == "success" && response.rates.isNotEmpty()) { "FX provider answered ${response.result}" }
            val date =
                Instant
                    .fromEpochSeconds(response.lastUpdateUnix)
                    .toLocalDateTime(TimeZone.UTC)
                    .date
                    .toString()
            FxSnapshot(rateDate = date, ratesPerUsd = response.rates.filterKeys { it != base })
        }

    /** The provider lists codes only; names come from [CurrencyNames]. */
    override suspend fun fetchCurrencies(): AppResult<Map<String, String>> =
        when (val latest = fetchLatest()) {
            is AppResult.Ok -> AppResult.Ok((latest.value.ratesPerUsd.keys + "USD").associateWith { CurrencyNames.nameOf(it) })
            is AppResult.Err -> latest
        }

    private suspend fun <T> call(block: suspend () -> T): AppResult<T> =
        try {
            AppResult.Ok(withTimeout(TIMEOUT_MS) { block() })
        } catch (e: TimeoutCancellationException) {
            AppResult.Err(AppError.Network(AppError.Network.Kind.Timeout, e))
        } catch (e: CancellationException) {
            throw e // never swallow structured-concurrency cancellation
        } catch (e: Exception) {
            AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable, e))
        }

    /** `{ "result":"success", "time_last_update_unix":1797897751, "base_code":"USD", "rates":{ "KES":129.2, ... } }`. */
    @Serializable
    private data class LatestResponse(
        val result: String = "",
        @SerialName("time_last_update_unix") val lastUpdateUnix: Long = 0,
        val rates: Map<String, Double> = emptyMap(),
    )

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
