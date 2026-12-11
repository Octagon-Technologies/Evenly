package app.splitevenly.data.remote

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

/**
 * Receipt OCR answers only after the model finishes (often past 10 s), and OkHttp's default read timeout
 * is 10 s, so on Android a successful scan was dropped as a failure. The engine timeout here is shrunk to
 * 1 s and the server answers after 2 s, which reproduces that shape without a slow test.
 */
class HttpTimeoutOverrideTest {
    private lateinit var server: HttpServer

    @BeforeTest
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/slow") { exchange ->
            Thread.sleep(SERVER_DELAY_MS)
            val body = "done".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @AfterTest
    fun stopServer() = server.stop(0)

    private fun client() =
        HttpClient(OkHttp) {
            engine { config { readTimeout(1, TimeUnit.SECONDS) } }
            installEvenlyDefaults()
        }

    private val url get() = "http://127.0.0.1:${server.address.port}/slow"

    @Test
    fun engineTimeoutStillAppliesWithoutAnOverride() =
        runBlocking {
            client().use { http -> assertFails { http.get(url).bodyAsText() } }
            Unit
        }

    @Test
    fun perRequestTimeoutOutlastsTheEngineDefault() =
        runBlocking {
            client().use { http ->
                val body =
                    http
                        .get(url) {
                            timeout {
                                requestTimeoutMillis = 10_000
                                socketTimeoutMillis = 10_000
                            }
                        }.bodyAsText()
                assertEquals("done", body)
            }
        }

    private companion object {
        const val SERVER_DELAY_MS = 2_000L
    }
}
