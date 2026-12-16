package app.splitevenly.data.remote.supabase

import app.splitevenly.domain.people.MemberPair
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
private data class CombineParams(
    @SerialName("p_pairs") val pairs: List<PairParam>,
    @SerialName("p_now") val now: Long,
)

@Serializable
private data class PairParam(
    @SerialName("group_id") val groupId: String,
    @SerialName("from_user_id") val fromUserId: String,
    @SerialName("to_user_id") val toUserId: String,
)

/** What `combine_members` answers. [code] is set when [ok] is false. */
@Serializable
data class CombineResponse(
    val ok: Boolean,
    val code: String? = null,
)

/**
 * Merges typed-in names in their groups, all of them or none. A server move because the payments it
 * re-points belong to other people, whose rows this device may not rewrite. Safe to repeat. Throws on a
 * network failure.
 */
fun interface CombineGateway {
    suspend fun combine(
        pairs: List<MemberPair>,
        now: Long,
    ): CombineResponse
}

class SupabaseCombineGateway(
    private val client: SupabaseClient,
) : CombineGateway {
    override suspend fun combine(
        pairs: List<MemberPair>,
        now: Long,
    ): CombineResponse =
        client.postgrest
            .rpc("combine_members", CombineParams(pairs.map { PairParam(it.groupId, it.fromUserId, it.toUserId) }, now))
            .decodeAs<CombineResponse>()
}
