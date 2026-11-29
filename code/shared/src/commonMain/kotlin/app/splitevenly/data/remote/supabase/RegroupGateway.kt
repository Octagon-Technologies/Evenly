package app.splitevenly.data.remote.supabase

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
private data class MakeGroupParams(
    @SerialName("p_group_id") val groupId: String,
    @SerialName("p_name") val name: String,
    @SerialName("p_emoji") val emoji: String,
    @SerialName("p_base_currency") val baseCurrency: String,
    @SerialName("p_source_group_ids") val sourceGroupIds: List<String>,
    @SerialName("p_identity_plan") val identityPlan: List<FoldParam>,
    @SerialName("p_now") val now: Long,
)

@Serializable
private data class FoldParam(
    @SerialName("from_user_id") val fromUserId: String,
    @SerialName("to_user_id") val toUserId: String,
)

@Serializable
private data class SplitBackParams(
    @SerialName("p_group_id") val groupId: String,
    @SerialName("p_now") val now: Long,
)

/** What `make_group_from_quick_splits` / `split_group_back` answer. [code] is set when [ok] is false. */
@Serializable
data class RegroupResponse(
    val ok: Boolean,
    val code: String? = null,
    @SerialName("group_id") val groupId: String? = null,
)

/**
 * The two server moves behind "make a group from one-time bills" (docs/features/make-group-from-bills.md).
 * Not local-first: a move across several groups is atomic on the server or not at all. Throws on a
 * network failure; the caller reports that rather than pretending the move happened.
 */
interface RegroupGateway {
    suspend fun makeGroup(
        groupId: String,
        name: String,
        emoji: String,
        baseCurrency: String,
        sourceGroupIds: List<String>,
        folds: List<Pair<String, String>>,
        now: Long,
    ): RegroupResponse

    suspend fun splitBack(
        groupId: String,
        now: Long,
    ): RegroupResponse
}

class SupabaseRegroupGateway(
    private val client: SupabaseClient,
) : RegroupGateway {
    override suspend fun makeGroup(
        groupId: String,
        name: String,
        emoji: String,
        baseCurrency: String,
        sourceGroupIds: List<String>,
        folds: List<Pair<String, String>>,
        now: Long,
    ): RegroupResponse =
        client.postgrest
            .rpc(
                "make_group_from_quick_splits",
                MakeGroupParams(groupId, name, emoji, baseCurrency, sourceGroupIds, folds.map { FoldParam(it.first, it.second) }, now),
            ).decodeAs<RegroupResponse>()

    override suspend fun splitBack(
        groupId: String,
        now: Long,
    ): RegroupResponse = client.postgrest.rpc("split_group_back", SplitBackParams(groupId, now)).decodeAs<RegroupResponse>()
}
