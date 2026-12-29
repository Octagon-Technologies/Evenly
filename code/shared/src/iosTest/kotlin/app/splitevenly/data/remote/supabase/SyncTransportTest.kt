@file:OptIn(io.github.jan.supabase.annotations.SupabaseInternal::class, io.ktor.utils.io.InternalAPI::class, kotlinx.serialization.ExperimentalSerializationApi::class)

package app.splitevenly.data.remote.supabase

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.repository.GroupRepositoryImpl
import app.splitevenly.data.auth.SupabaseAuthSession
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.MemorySessionManager
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.entity.ExpenseEntity
import app.splitevenly.data.db.entity.ExpenseItemEntity
import app.splitevenly.data.db.entity.ExpenseSyncStateEntity
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.entity.HistoryEventEntity
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.db.entity.rowFingerprint
import app.splitevenly.data.db.entity.SettlementAllocationEntity
import app.splitevenly.data.db.entity.SettlementEntity
import app.splitevenly.data.db.inMemoryTestDatabase
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Run real PostgREST serialization + Room landing without opening a network socket. */
class SyncTransportTest {
    private val json = Json {
        namingStrategy = JsonNamingStrategy.SnakeCase
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private class Fixture : HttpClientEngineBase("ledger-fixture") {
        override val config = HttpClientEngineConfig()
        override val supportedCapabilities = setOf(io.ktor.client.plugins.HttpTimeoutCapability)
        lateinit var client: io.github.jan.supabase.SupabaseClient
        lateinit var gateway: SupabaseRemoteGroupGateway
        val writes = mutableListOf<Pair<String, String>>()
        var respond: (String, String, Int) -> String = { _, _, _ -> "[]" }

        /** The exact total a table reports in Content-Range, or null to report none (the old fixture). */
        var totals: (String) -> Int? = { null }

        /** Every GET, by table. Pull reads now run in parallel, so the list is guarded. */
        val reads = mutableListOf<String>()
        private val readsLock = Mutex()

        override suspend fun execute(data: HttpRequestData): HttpResponseData {
            val table = data.url.encodedPath.substringAfterLast('/')
            val body = (data.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
            if (data.method.value == "POST") writes += table to body
            if (data.method.value == "GET") readsLock.withLock { reads += table }
            val result = respond(table, body, data.url.parameters["offset"]?.toInt() ?: 0)
            val total = totals(table)
            val headers =
                if (total == null) {
                    headersOf(HttpHeaders.ContentType, "application/json")
                } else {
                    headersOf(
                        HttpHeaders.ContentType to listOf("application/json"),
                        HttpHeaders.ContentRange to listOf("*/$total"),
                    )
                }
            return HttpResponseData(
                if (result == "deny") HttpStatusCode.Forbidden else HttpStatusCode.OK,
                GMTDate(), headers, HttpProtocolVersion.HTTP_1_1,
                ByteReadChannel(if (result == "deny") """{"code":"42501","message":"denied"}""" else result), callContext(),
            )
        }
    }

    private fun withDb(block: suspend (EvenlyDatabase, SyncEngine, Fixture) -> Unit) = runTest {
        val db = inMemoryTestDatabase()
        val fixture = Fixture()
        val client = createSupabaseClient("https://test.invalid", "fixture") {
            httpEngine = fixture
            defaultSerializer = KotlinXSerializer(json)
            install(Postgrest)
        }
        try {
            fixture.client = client
            val engine = SyncEngine(client, db)
            fixture.gateway = SupabaseRemoteGroupGateway(client, db, engine)
            block(db, engine, fixture)
        } finally {
            client.close()
            db.close()
        }
    }

    private fun expense(id: String) = ExpenseEntity(
        id = id, groupId = "g", title = "Dinner", amountSubunits = 3000, currency = "USD",
        payerUserId = "p", expenseDate = "2026-12-13", splitMode = "EVEN", createdBy = "a",
        rowVersion = 2, splitVersion = 2, createdAt = 1, updatedAt = 5,
    )

    private fun member(id: String) = MemberEntity(id = id, groupId = id, userId = "a", joinedAt = 1, createdAt = 1, updatedAt = 1)

    @Test
    fun invitePreviewReturnsServerNamesAndHistoryWithoutSeedingRoom() = withDb { db, _, fake ->
        fake.respond = { table, _, _ ->
            when (table) {
                "preview_mobile_group_invite" ->
                    """{"group_id":"g","name":"Fall Break","emoji":"✈️","already_member":false,"member_names":["Bob","Steve","Alex"],"candidates":[{"user_id":"steve","display_name":"Steve","expense_count":1,"owed_subunits":800,"currency":"KES","currency_count":1}]}"""
                "preview_mobile_invite_claim" ->
                    """{"display_name":"Steve","owed":[{"title":"Dinner","amount_subunits":800,"currency":"KES"}],"paid":[]}"""
                else -> error("Unexpected invite action $table")
            }
        }
        val result = fake.gateway.previewInvite("token") as AppResult.Ok
        val preview = requireNotNull(result.value)
        assertEquals(listOf("Bob", "Steve", "Alex"), preview.memberNames)
        assertEquals(800L, preview.candidates.single().owedSubunits)
        val history = requireNotNull((fake.gateway.inviteClaimPreview("token", "steve") as AppResult.Ok).value)
        assertEquals("Dinner", history.owed.single().title)
        assertEquals(800L, history.owedTotalSubunits)
        assertTrue(db.memberDao().allForSync().isEmpty())
        assertTrue(db.groupDao().allForSync().isEmpty())
        assertTrue(db.userDao().allForSync().isEmpty())
    }

    @Test
    fun acknowledgedJoinAdoptsCanonicalMembershipIdAndFingerprintsIt() = withDb { db, _, fake ->
        val g = group("g")
        val provisional = member("g").copy(id = "local", status = MemberEntity.STATUS_LEFT)
        val canonical = provisional.copy(id = "server", status = MemberEntity.STATUS_ACTIVE)
        db.groupDao().upsert(g)
        db.memberDao().upsert(provisional)
        fake.respond = { table, _, _ ->
            assertEquals("confirm_mobile_group_invite", table)
            json.encodeToString(ConfirmedInvite(g, canonical))
        }
        assertTrue(fake.gateway.confirmInvite("token", "a", "local") is AppResult.Ok)
        assertEquals(listOf(canonical), db.memberDao().allForSync())
        assertEquals(rowFingerprint(canonical), db.rowSyncStateDao().forTable("members").single().syncedHash)
    }

    /** Holding the sync lock stands in for a slow pull: an add that waited for it would time out here. */
    @Test
    fun aTypedNameIsInTheRosterWhileASyncIsStillRunning() = withDb { db, engine, fake ->
        db.cachePreview(group("g"))
        val groups = GroupRepositoryImpl(
            db.groupDao(), db.memberDao(), db.userDao(), db.expenseDao(), db.placeholderMergeDao(),
            db.placeholderClaimAnswerDao(), remoteGroups = fake.gateway,
        )
        engine.withAccountSync("a") {
            val added = withContext(Dispatchers.Default) {
                withTimeout(5_000) { groups.addPlaceholder(GroupId("g"), "Steve", createdBy = UserId("a")) }
            }
            assertTrue(added is AppResult.Ok)
            assertEquals(listOf("Steve"), db.memberDao().observeActiveMembersWithUser("g").first().map { it.displayName })
        }
        assertTrue(fake.writes.isEmpty(), "adding a name must not call the server")

        assertTrue(engine.push("a") is AppResult.Ok)
        assertEquals(listOf("members", "users"), fake.writes.map { it.first }.filter { it == "members" || it == "users" })
    }

    @Test
    fun paginatesMembershipAndNestedRowsPastAnUnknownRestCap() = withDb { db, engine, fake ->
        fake.respond = { table, _, offset ->
            when (table) {
                "members" -> json.encodeToString(listOf(member("g"), member("second")).drop(offset).take(1))
                "expenses" -> json.encodeToString(listOf(expense("first"), expense("last")).drop(offset).take(1))
                else -> "[]"
            }
        }
        assertTrue(engine.pull("a") is AppResult.Ok)
        assertEquals(setOf("g", "second"), db.memberDao().allForSync().map { it.id }.toSet())
        assertEquals(setOf("first", "last"), db.expenseDao().allForSync().map { it.id }.toSet())
    }

    @Test
    fun aReportedTotalEndsEachQueryWithoutATrailingEmptyRequest() = withDb { db, engine, fake ->
        fake.respond = { table, _, offset ->
            when (table) {
                "members" -> json.encodeToString(listOf(member("g"), member("second")).drop(offset))
                "expenses" -> json.encodeToString(listOf(expense("first"), expense("last")).drop(offset))
                else -> "[]"
            }
        }
        fake.totals = { table -> if (table == "members" || table == "expenses") 2 else 0 }
        assertTrue(engine.pull("a") is AppResult.Ok)
        assertEquals(
            setOf("first", "last"),
            db
                .expenseDao()
                .allForSync()
                .map { it.id }
                .toSet(),
        )
        // One request per query: the membership lookup and the roster both read `members` once.
        assertEquals(2, fake.reads.count { it == "members" })
        assertEquals(1, fake.reads.count { it == "expenses" })
    }

    @Test
    fun aQueryFailingMidPullLandsNothing() = withDb { db, engine, fake ->
        fake.respond = { table, _, offset ->
            when (table) {
                "members" -> json.encodeToString(listOf(member("g")).drop(offset))
                "expenses" -> json.encodeToString(listOf(expense("first")).drop(offset))
                // Expense-keyed, so it runs after the group-level queries have already answered.
                "receipts" -> "deny"
                else -> "[]"
            }
        }
        assertTrue(engine.pull("a") is AppResult.Err)
        assertTrue(db.memberDao().allForSync().isEmpty())
        assertTrue(db.expenseDao().allForSync().isEmpty())
    }

    @Test
    fun rejectedExpenseKeepsItsOwnDirtyStateWithoutBlockingItsNeighbour() = withDb { db, engine, fake ->
        for (id in listOf("bad", "good")) {
            db.expenseDao().upsert(expense(id))
            db.expenseSyncStateDao().upsert(ExpenseSyncStateEntity(id, 1, 1))
        }
        fake.respond = { _, body, _ ->
            if (body.contains("bad")) "deny" else """{"status":"merged","expense":${json.encodeToString(expense("good"))}}"""
        }
        assertTrue(engine.push("a") is AppResult.Err)
        assertEquals(mapOf("bad" to 1L, "good" to 2L), db.expenseSyncStateDao().all().associate { it.expenseId to it.syncedVersion })
    }

    @Test
    fun aLaterClockCannotReactivateAVoidedPaymentOnEitherDevice() = withDb { db, engine, fake ->
        val active = SettlementEntity(id = "paid", groupId = "g", fromUserId = "a", toUserId = "p",
            paymentCurrency = "USD", paymentAmountSubunits = 500, settledAt = 1,
            createdBy = "a", createdAt = 1, updatedAt = 100)
        val void = active.copy(updatedAt = 9, deletedAt = 9)
        db.settlementDao().upsert(active)
        db.settlementDao().upsert(void.copy(id = "local"))
        fake.respond = { table, _, offset ->
            if (offset != 0) "[]" else when (table) {
                "members" -> json.encodeToString(listOf(member("g")))
                "settlements" -> json.encodeToString(listOf(void, active.copy(id = "local")))
                else -> "[]"
            }
        }
        assertTrue(engine.pull("a") is AppResult.Ok)
        assertEquals(mapOf("paid" to 9L, "local" to 9L), db.settlementDao().allForSync().associate { it.id to it.deletedAt })
        assertEquals(listOf("paid"), db.rowSyncStateDao().forTable("settlements").map { it.rowId })
    }

    private fun removal(status: String, kept: (SettlementEntity) -> List<SettlementEntity>?, check: suspend (EvenlyDatabase, SyncEngine, Fixture) -> Unit) =
        withDb { db, engine, fake ->
            val live = SettlementEntity(id = "paid", groupId = "g", fromUserId = "b", toUserId = "a",
                paymentCurrency = "USD", paymentAmountSubunits = 500, settledAt = 1,
                createdBy = "b", createdAt = 1, updatedAt = 1)
            val gone = live.copy(deletedAt = 9, updatedAt = 9, rowVersion = 2)
            // Removed on purpose, with no payer change behind it: must never ride along or come back.
            val other = gone.copy(id = "mine")
            db.settlementDao().upsert(gone)
            db.settlementDao().upsert(other)
            db.historyEventDao().upsert(HistoryEventEntity(id = "h", expenseId = "e", groupId = "g", actorUserId = "a",
                type = "SETTLEMENT_REMOVED", detail = "removed:500:b:payer:e:paid", createdAt = 9))
            db.historyEventDao().upsert(HistoryEventEntity(id = "h2", expenseId = "e", groupId = "g", actorUserId = "a",
                type = "SETTLEMENT_REMOVED", detail = "removed:500:b", createdAt = 9))
            db.expenseDao().upsert(expense("e"))
            db.expenseSyncStateDao().upsert(ExpenseSyncStateEntity("e", 1, 1))
            val keptJson = kept(live)?.let { ""","kept_payments":${json.encodeToString(it)}""" }.orEmpty()
            fake.respond = { table, _, _ ->
                if (table == "merge_expense") """{"status":"$status","expense":${json.encodeToString(expense("e"))}$keptJson}""" else "[]"
            }
            assertTrue(engine.push("a") is AppResult.Ok)
            val sent = fake.writes.first { it.first == "merge_expense" }.second
            assertTrue(sent.contains(""""void_payment_ids":["paid"]"""), sent)
            assertTrue(sent.contains(""""payer_user_id":"p""""), sent)
            check(db, engine, fake)
        }

    private suspend fun live(db: EvenlyDatabase) = db.settlementDao().allForSync().filter { it.deletedAt == null }.map { it.id }

    @Test
    fun aPayerChangeSendsThePaymentsItRemoves() = removal("merged", { emptyList() }) { db, engine, _ ->
        assertTrue(live(db).isEmpty())
        assertEquals(0, engine.countPendingLocalWrites())
    }

    @Test
    fun aLostPayerChangePutsItsPaymentsBackAndNoOthers() = removal("superseded", { listOf(it) }) { db, engine, fake ->
        assertEquals(listOf("paid"), live(db))
        assertTrue(fake.writes.filter { it.first == "settlements" || it.first == "save_payment" }.none { it.second.contains(""""id":"paid"""") })
        assertEquals("kept:500:b", db.historyEventDao().allForSync().single { it.id == "h" }.detail)
        assertEquals("removed:500:b", db.historyEventDao().allForSync().single { it.id == "h2" }.detail)
        assertEquals(0, engine.countPendingLocalWrites())
    }

    @Test
    fun aServerWithoutTheRuleLeavesThePaymentsCounting() = removal("superseded", { null }) { db, _, _ ->
        assertEquals(listOf("paid"), live(db))
    }

    @Test
    fun pendingPaymentCannotSendAnUnallocatedHeader() = withDb { db, engine, fake ->
        db.settlementDao().upsert(
            SettlementEntity(id = "s", groupId = "g", fromUserId = "a", toUserId = "p",
                paymentCurrency = "USD", paymentAmountSubunits = 500, settledAt = 1,
                createdBy = "a", createdAt = 1, updatedAt = 1),
        )
        db.settlementDao().upsertAllocation(
            SettlementAllocationEntity(id = "credit", settlementId = "s", shareId = "owed", groupId = "g",
                appliedAmountSubunits = 500, appliedCurrency = "USD", createdAt = 1),
        )
        fake.respond = { table, _, _ -> if (table == "save_payment" || table == "settlement_allocations") "deny" else "[]" }
        assertTrue(engine.push("a") is AppResult.Err)
        assertTrue(db.rowSyncStateDao().forTable("settlements").isEmpty())
        assertTrue(db.rowSyncStateDao().forTable("settlement_allocations").isEmpty())
        fake.respond = { _, _, _ -> "[]" }
        assertTrue(engine.push("a") is AppResult.Ok)
        assertEquals(listOf("save_payment", "save_payment"), fake.writes.map { it.first })
        assertTrue(fake.writes.all { it.second.contains("credit") && it.second.contains("p_payment") })
        assertEquals(0, engine.countPendingLocalWrites())
    }

    @Test
    fun rejectedMenuAndItsNoticeLandTogetherWithoutAStaleChildPush() = withDb { db, engine, fake ->
        val bill = expense("menu").copy(splitMode = "ITEMIZED")
        val winner = bill.copy(amountSubunits = 4000, updatedAt = 4, rowVersion = 3)
        val line = ExpenseItemEntity(
            id = "soup", expenseId = "menu", groupId = "g", label = "Soup", quantity = 1,
            unitPriceSubunits = 3000, lineTotalSubunits = 3000, sortOrder = 0, createdAt = 1, updatedAt = 5,
        )
        db.expenseDao().upsert(bill)
        db.expenseSyncStateDao().upsert(ExpenseSyncStateEntity("menu", 1, 1))
        db.expenseItemDao().upsertAll(listOf(line, line.copy(id = "local-only")))
        val canonical = line.copy(lineTotalSubunits = 4000, unitPriceSubunits = 4000, updatedAt = 4)
        val rejection = """{"status":"superseded","expense":${json.encodeToString(winner)}}"""
        fake.respond = { table, _, _ ->
            when (table) {
                "save_bill" -> """{"expense":$rejection,"canonical":{"items":[${json.encodeToString(canonical)}],"claims":[],"portions":[],"participants":[]}}"""
                "merge_expense" -> rejection
                else -> "[]"
            }
        }
        repeat(2) { assertTrue(engine.push("a") is AppResult.Ok) }
        assertEquals(listOf("save_bill"), fake.writes.map { it.first })
        assertEquals(4000L, db.expenseDao().getById("menu")?.amountSubunits)
        assertEquals(4000L, db.expenseItemDao().getByExpense("menu").single().lineTotalSubunits)
        assertTrue(db.expenseItemDao().allForSync().single { it.id == "local-only" }.deletedAt != null)
        assertTrue(db.supersededNoticeDao().observeForExpense("menu").first() != null)
        assertEquals(0, engine.countPendingLocalWrites())
    }

    private fun group(id: String) = GroupEntity(
        id = id, name = "Trip", inviteToken = "invite-$id", adminUserId = "a", createdBy = "a",
        createdAt = 1, updatedAt = 1,
    )

    @Test
    fun anInvitePreviewDoesNotPublishANewGroupAndRotationUsesTheServerToken() = withDb { db, engine, fake ->
        val remote = group("foreign")
        fake.respond = { table, _, _ ->
            when (table) {
                "resolve_group_by_invite_token" -> json.encodeToString(listOf(remote))
                "groups" -> json.encodeToString(listOf(remote.copy(inviteToken = "rotated")))
                else -> "[]"
            }
        }
        assertEquals(remote, fake.gateway.resolveByToken(remote.inviteToken))
        assertEquals(null, db.groupDao().getById(remote.id))
        assertEquals(0, engine.countPendingLocalWrites())
        db.groupDao().upsert(remote)
        assertEquals(1, engine.countPendingLocalWrites())
        assertEquals(remote, fake.gateway.resolveByToken(remote.inviteToken))
        assertEquals(0, engine.countPendingLocalWrites())
        val edited = remote.copy(name = "Unsaved")
        db.groupDao().upsert(edited)
        assertEquals(remote, fake.gateway.resolveByToken(remote.inviteToken))
        assertEquals(edited, db.groupDao().getById(remote.id))
        assertEquals(1, engine.countPendingLocalWrites())
        assertEquals("rotated", fake.gateway.currentInvite(remote.id))
    }

    @Test
    fun legacyPreviewCannotPoisonANewGroupBatch() = withDb { db, engine, fake ->
        db.groupDao().upsert(group("legacy"))
        db.groupDao().upsert(group("created"))
        fake.respond = { table, body, _ -> if (table == "groups" && body.contains("legacy")) "deny" else "[]" }
        assertTrue(engine.push("a") is AppResult.Err)
        assertEquals(listOf("created"), db.rowSyncStateDao().forTable("groups").map { it.rowId })
        assertEquals(1, engine.countPendingLocalWrites())
    }

    @Test
    fun departureWaitsForGroupWritesAndOtherGroupsStillProgress() = withDb { db, engine, fake ->
        db.memberDao().upsert(member("g").copy(status = "LEFT", leftAt = 9, updatedAt = 9))
        db.memberDao().upsert(member("other"))
        db.groupDao().upsert(group("g").copy(adminUserId = "friend", updatedAt = 9))
        db.memberDao().upsert(member("g").copy(id = "successor", userId = "friend", isAdmin = true, updatedAt = 9))
        db.expenseDao().upsert(expense("offline"))
        db.expenseSyncStateDao().upsert(ExpenseSyncStateEntity("offline", 1, 1))
        fake.respond = { table, _, _ -> if (table == "merge_expense") "deny" else "[]" }
        assertTrue(engine.push("a") is AppResult.Err)
        assertTrue(fake.writes.none { (t, body) -> t == "leave_group" || body.contains("LEFT") })
        assertEquals(listOf("other"), db.rowSyncStateDao().forTable("members").map { it.rowId })
        fake.respond = { table, _, _ ->
            if (table == "merge_expense") """{"status":"merged","expense":${json.encodeToString(expense("offline"))}}""" else "[]"
        }
        assertTrue(engine.push("a") is AppResult.Ok)
        assertEquals("leave_group", fake.writes.last().first)
        assertTrue(fake.writes.last().second.contains("successor"))
        assertTrue(fake.writes.dropLast(1).none { (name, body) -> name == "groups" || body.contains("successor") })
        assertEquals(0, engine.countPendingLocalWrites())
    }

    @Test
    fun expiredAccountCannotGiveASecondAccountItsDirtyBill() = switchAfterExpiry(dirty = true)

    @Test
    fun expiredAccountDoesNotLeaveItsCleanBillInTheNextCache() = switchAfterExpiry(dirty = false)

    private fun switchAfterExpiry(dirty: Boolean) = runTest {
        withContext(Dispatchers.Default) {
            val db = inMemoryTestDatabase()
            val fixture = Fixture()
            val client = createSupabaseClient("https://test.invalid", "fixture") {
                httpEngine = fixture
                defaultSerializer = KotlinXSerializer(json)
                install(Auth) {
                    autoLoadFromStorage = false
                    sessionManager = MemorySessionManager()
                    codeVerifierCache = io.github.jan.supabase.auth.MemoryCodeVerifierCache()
                    alwaysAutoRefresh = false
                    enableLifecycleCallbacks = false
                    autoSetupPlatform = false
                }
                install(Postgrest)
            }
            val job = SupervisorJob()
            try {
                val sync = SyncEngine(client, db)
                val auth = SupabaseAuthSession(
                    client, db.userDao(), sync, scope = CoroutineScope(job + Dispatchers.Default),
                    signOutWipeDao = db.signOutWipeDao(),
                )
                suspend fun login(id: String) {
                    client.auth.importSession(
                        UserSession("fixture-$id", "", expiresIn = 3600, tokenType = "bearer",
                            user = UserInfo(aud = "authenticated", id = id)),
                    )
                    withTimeout(10_000) {
                        combine(auth.currentUserId, client.auth.sessionStatus) { owner, status ->
                            owner?.value == id || status is SessionStatus.NotAuthenticated
                        }.first { it }
                    }
                }
                login("a")
                withTimeout(10_000) { sync.hydration.observe("a").first { it is HydrationState.Done } }
                assertEquals(0, sync.countPendingLocalWrites("a"))
                val original = expense("private")
                db.expenseDao().upsert(original)
                if (!dirty) db.expenseSyncStateDao().upsert(ExpenseSyncStateEntity("private", 2, 2))
                client.auth.clearSession()
                withTimeout(10_000) { auth.currentUserId.first { it == null } }
                assertEquals(original, db.expenseDao().allForSync().single())
                login("b")
                if (dirty) {
                    assertEquals(null, auth.currentUserId.value)
                    assertEquals(null, db.userDao().getById("b"))
                    sync.push("a")
                    sync.push("b")
                    assertTrue(fixture.writes.none { "private" in it.second })
                    assertEquals(original, db.expenseDao().allForSync().single())
                    login("a")
                    assertEquals("a", auth.currentUserId.value?.value)
                    assertEquals(original, db.expenseDao().allForSync().single())
                } else {
                    assertEquals("b", auth.currentUserId.value?.value)
                    assertTrue(db.expenseDao().allForSync().isEmpty())
                    assertEquals(null, db.userDao().getById("a"))
                    assertEquals("b", db.userDao().getById("b")?.id)
                }
            } finally {
                job.cancelAndJoin()
                client.close()
                db.close()
            }
        }
    }

    @Test
    fun legacyCacheNeedsARestoredOwnerAndSurvivesANewEngine() = withDb { db, engine, fake ->
        val original = expense("unsent")
        db.expenseDao().upsert(original)
        var cleared = 0
        assertEquals(
            app.splitevenly.domain.auth.CacheIssue.UnattributedChanges,
            engine.prepareAccount("b", restoredSession = false) { cleared++ },
        )
        assertEquals(null, engine.prepareAccount("a", restoredSession = true) { cleared++ })
        assertEquals(
            app.splitevenly.domain.auth.CacheIssue.PreviousAccount,
            SyncEngine(fake.client, db).prepareAccount("b", restoredSession = true) { cleared++ },
        )
        assertEquals(0, cleared)
        assertEquals(original, db.expenseDao().allForSync().single())
        db.expenseSyncStateDao().upsert(ExpenseSyncStateEntity(original.id, 2, 2))
        val failure = runCatching { engine.prepareAccount("b", false) { error("keychain failed") } }
        assertTrue(failure.isFailure)
        assertEquals(original, db.expenseDao().allForSync().single())
        assertEquals(null, engine.prepareAccount("b", false) { cleared++ })
        assertEquals(1, cleared)
        assertTrue(db.expenseDao().allForSync().isEmpty())
    }
}
