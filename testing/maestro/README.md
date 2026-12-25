# Repeatable app tests (no AI)

Needs a debug build on a running Android emulator: `maestro test testing/maestro`. Flows sign in as the debug test
account, which writes to production, so they only touch groups starting with "SKY".
