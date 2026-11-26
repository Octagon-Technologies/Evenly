package app.splitevenly.ui.screen.expense

/** A participant the expense can be split between (real members are passed by the route). */
data class AddParticipantUi(
    val userId: String,
    val name: String,
    val isMe: Boolean,
)

internal val DemoParticipants =
    listOf(
        AddParticipantUi("u1", "You", true),
        AddParticipantUi("u2", "Andrew", false),
        AddParticipantUi("u3", "Bob", false),
        AddParticipantUi("u4", "Maya", false),
    )
