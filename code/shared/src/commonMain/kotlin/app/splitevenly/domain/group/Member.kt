package app.splitevenly.domain.group

import app.splitevenly.core.id.UserId
import app.splitevenly.domain.settlement.PaymentApp

/**
 * A group member joined to its user for display (02 §3.5 + §3.2). [displayName] is null only when
 * the user row has not synced yet (the join is tolerant so members never silently vanish from a
 * roster). Placeholders ([isPlaceholder]) participate in splits but never sign in.
 *
 * [paymentHandles] is the member's own per-payee handles (03 §5.1) — only the apps they've set. The
 * settle screen reads the *payee's* map to deep-link into the right app; it's empty for placeholders.
 * [preferredPaymentApp] is the member's own favourite among those — the settle screen highlights it as
 * the default way to pay them (null when unset).
 *
 * [joinedByLink] marks a placeholder the person created for themselves by opening the group or bill
 * link on the web (`create_web_placeholder` sets `created_by` to the placeholder's own id). It tells a
 * friend who joined without the app apart from a name someone typed in.
 */
data class Member(
    val userId: UserId,
    val displayName: String?,
    val isPlaceholder: Boolean,
    val isAdmin: Boolean,
    val joinedAt: Long,
    val paymentHandles: Map<PaymentApp, String> = emptyMap(),
    val preferredPaymentApp: PaymentApp? = null,
    val joinedByLink: Boolean = false,
)

/**
 * Whether anyone besides [me] has joined this group themselves: a real account, or a web guest who
 * named themselves from a link. Hand-typed names don't count, because they prove nobody opened the link.
 * The group's invite card stays up until this is true (docs/features/feedback-round-nov-2026.md, W6).
 */
fun List<Member>.someoneElseJoined(me: UserId?): Boolean = any { it.userId != me && (!it.isPlaceholder || it.joinedByLink) }
