package app.splitevenly.domain.group

import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId

/**
 * Domain view of a group (02 §3.4). Pure Kotlin — no Room types cross the repository boundary
 * (06 §3). [adminUserId] is null when the group is abandoned (zero active members, AC-INV-005).
 */
data class Group(
    val id: GroupId,
    val name: String,
    val emoji: String,
    val baseCurrency: String,
    val adminUserId: UserId?,
    val inviteToken: String,
    val createdAt: Long,
    /**
     * Set only when the group is in Recently deleted. Every stream but
     * [app.splitevenly.domain.repository.GroupRepository.observeGroupIncludingDeleted] filters these
     * out, so a non-null value here means the caller deliberately asked to see the tombstone.
     */
    val deletedAt: Long? = null,
    val deletedBy: UserId? = null,
    val kind: GroupKind = GroupKind.Group,
    /** The group this one-time bill moved into, if it has (docs/features/make-group-from-bills.md). */
    val mergedIntoGroupId: GroupId? = null,
    val splitBackAt: Long? = null,
) {
    val isQuick: Boolean get() = kind == GroupKind.Quick

    /** Retired by "make a group" or its undo: no list shows it, and it is never restorable. */
    val isRetired: Boolean get() = mergedIntoGroupId != null || splitBackAt != null
}

/** A normal group, or a quick split: a hidden group holding one bill (docs/features/one-time-splits.md). */
enum class GroupKind { Group, Quick }

/**
 * Input to [app.splitevenly.domain.repository.GroupRepository.createGroup]. The creator becomes
 * the first member and admin; [baseCurrency] defaults to the creator's currency at the call site
 * (D-27) — here it is explicit.
 */
data class NewGroup(
    val name: String,
    val baseCurrency: String,
    val creatorUserId: UserId,
    val emoji: String = "💸",
    val kind: GroupKind = GroupKind.Group,
)
