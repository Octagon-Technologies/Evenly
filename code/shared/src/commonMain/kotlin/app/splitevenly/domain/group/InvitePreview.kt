package app.splitevenly.domain.group

import app.splitevenly.core.id.GroupId

/** Display-only invite information. No account/profile rows enter the cache before membership. */
data class InvitePreview(
    val groupId: GroupId,
    val name: String,
    val emoji: String,
    val memberNames: List<String>,
    val candidates: List<UnclaimedName>,
    val alreadyMember: Boolean,
)

