package app.splitevenly.data.remote.supabase

import io.github.jan.supabase.annotations.SupabaseInternal
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.RealtimeMessage
import io.github.jan.supabase.realtime.realtime
import io.github.jan.supabase.realtime.websocket.RealtimeWebsocket
import io.github.jan.supabase.realtime.websocket.RealtimeWebsocketFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/** Runs [SyncManager.followDoorbell] through the real supabase-kt client over a fake socket. */
@OptIn(ExperimentalCoroutinesApi::class, SupabaseInternal::class)
class DoorbellTest {
    private val server = FakeServer()
    private var pulls = 0

    @Test
    fun aRingPulls() = runTest {
        follow()
        assertEquals(1, pulls, "subscribing pulls once")
        server.ring()
        advanceTimeBy(2_000)
        assertEquals(2, pulls)
    }

    @Test
    fun aChannelTheServerClosedIsReplaced() = runTest {
        follow()
        server.say("phx_close", "{}")
        advanceTimeBy(30_000)
        assertEquals(2, server.joins, "a new channel was joined")
        assertEquals(2, pulls, "whatever rang while it was closed is fetched")
        server.ring()
        advanceTimeBy(2_000)
        assertEquals(3, pulls)
    }

    @Test
    fun aHealthyChannelIsKept() = runTest {
        follow()
        advanceTimeBy(300_000)
        assertEquals(1, server.joins)
        assertEquals(1, pulls)
    }

    private fun TestScope.follow() {
        val client = createSupabaseClient("https://test.supabase.co", "key") {
            coroutineDispatcher = StandardTestDispatcher(testScheduler)
            install(Realtime) { websocketFactory = server }
        }
        backgroundScope.launch { SyncManager.followDoorbell(client.realtime) { pulls++ } }
        advanceTimeBy(2_000)
    }

    /** Answers joins, leaves and heartbeats the way Supabase Realtime does. */
    private class FakeServer : RealtimeWebsocketFactory {
        var joins = 0
        private var inbox = Channel<RealtimeMessage>(Channel.UNLIMITED)

        fun say(event: String, payload: String, topic: String = TOPIC, ref: String? = null) {
            inbox.trySend(RealtimeMessage(topic, event, Json.parseToJsonElement(payload).jsonObject, ref))
        }

        fun ring() = say(
            "postgres_changes",
            """{"ids":[7],"data":{"type":"INSERT","schema":"public","table":"group_activity",
                "commit_timestamp":"2026-12-26T10:11:27Z","columns":[],"record":{"group_id":"g"},"errors":null}}""",
        )

        override suspend fun create(url: String): RealtimeWebsocket {
            inbox = Channel(Channel.UNLIMITED)
            return Socket()
        }

        private inner class Socket : RealtimeWebsocket {
            private val gone = CompletableDeferred<Unit>()
            override val hasIncomingMessages get() = !gone.isCompleted

            override suspend fun receive() = inbox.receive()

            override suspend fun send(message: RealtimeMessage) {
                when (message.event) {
                    "phx_join" -> {
                        joins++
                        say(
                            "phx_reply",
                            """{"status":"ok","response":{"postgres_changes":
                                [{"id":7,"event":"*","schema":"public","table":"group_activity"}]}}""",
                        )
                    }
                    "phx_leave", "heartbeat" -> say("phx_reply", """{"status":"ok","response":{}}""", message.topic, message.ref)
                }
            }

            override suspend fun blockUntilDisconnect() = gone.await()

            override fun disconnect() {
                gone.complete(Unit)
            }
        }
    }

    private companion object {
        const val TOPIC = "realtime:evenly-sync"
    }
}
