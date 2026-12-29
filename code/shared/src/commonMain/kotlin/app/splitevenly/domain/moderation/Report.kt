package app.splitevenly.domain.moderation

import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.feedback.FeedbackOutcome

/**
 * Reasons on the report form (docs/features/report-and-block.md). Like [app.splitevenly.domain.feedback.FeedbackCategory],
 * each `wire` value is checked by the `feedback` edge function and by a constraint in `schema.sql`.
 */
enum class ReportReason(
    val wire: String,
    val label: String,
) {
    Harassment("harassment", "Harassment or threats"),
    SexualOrViolent("sexual_violent", "Sexual or violent content"),
    Scam("scam", "Scam or fake debt"),
    Spam("spam", "Spam"),
    Other("other", "Something else"),
}

enum class ReportKind(
    val wire: String,
) {
    Bill("bill"),
    Photo("photo"),
    Person("person"),
}

/** What is being reported. The server looks up who added it, so the app never names the accused. */
data class ReportTarget(
    val kind: ReportKind,
    val subjectId: String,
    val groupId: GroupId,
)

/** Implemented by `data/repository/FeedbackOutbox`. Bound only when Supabase is configured. */
interface ReportSubmitter {
    suspend fun report(
        target: ReportTarget,
        reason: ReportReason,
        note: String,
    ): FeedbackOutcome
}

/** [displayName] is null when this device no longer knows their name. */
data class BlockedPerson(
    val userId: UserId,
    val displayName: String?,
    val blockedAt: Long,
)

/** What a bill added by someone you blocked is called everywhere. */
const val HIDDEN_BILL_NAME = "Hidden bill"
