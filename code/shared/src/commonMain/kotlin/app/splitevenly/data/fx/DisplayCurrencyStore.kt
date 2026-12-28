package app.splitevenly.data.fx

import app.splitevenly.platform.SecureStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * The currency this phone last showed each person's balance in, keyed by `Person.key` (owner call, 2026-12-22:
 * remembered per person, on this device only, never synced), and each People list's, keyed by `listCurrencyKey`. One small JSON map in [SecureStorage], the app's
 * device-local key-value store, loaded once and kept in memory so every list row reads it without a disk hit.
 * Sign-out's [SecureStorage.clear] forgets it, which is fine: it is a view preference.
 */
class DisplayCurrencyStore(
    private val storage: SecureStorage,
) {
    private val byPerson = MutableStateFlow<Map<String, String>>(emptyMap())
    private val lock = Mutex()
    private var loaded = false

    /** Every remembered choice. Starts empty and fills once [load] has read storage. */
    val choices: StateFlow<Map<String, String>> = byPerson.asStateFlow()

    suspend fun load() {
        lock.withLock {
            if (loaded) return
            loaded = true
            val saved = storage.getString(KEY)?.let { runCatching { Json.decodeFromString<Map<String, String>>(it) }.getOrNull() }
            byPerson.update { saved.orEmpty() + it }
        }
    }

    suspend fun set(
        personKey: String,
        currency: String,
    ) {
        load()
        lock.withLock {
            byPerson.update { it + (personKey to currency) }
            storage.putString(KEY, Json.encodeToString(byPerson.value))
        }
    }

    private companion object {
        const val KEY = "display_currency_by_person"
    }
}
