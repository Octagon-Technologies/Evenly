# "I signed up. Where are my books?" (W9)

**Status:** future feature, not scheduled. Design-first: needs a mock and a server design before any code.
**Origin:** November 2026 tester feedback (`feedback-round-nov-2026.md`, W9).
**Related:** [unified-balances-and-cross-group-claims.md](unified-balances-and-cross-group-claims.md) already
covers the *second* half (claim one group, get offered the rest). This brief is about the *first* step.

## The problem

Ann uses Evenly. Bob doesn't yet, so Ann adds him to her groups and one-time bills as a **typed name**,
"Bob". Over a few weeks Bob has expenses and debts in three of Ann's groups, all hanging off that name.

Then Bob installs Evenly and signs up. **He sees an empty home.** Nothing connects his new account to the
"Bob" in Ann's books. Today the only bridge is: Ann sends him a *group* invite link, he opens it, and
answers "Is this you?" for that one group. If he signs up any other way (App Store, a friend's word, a bill
link), his history stays stranded under a name he doesn't own.

In short: the person most likely to sign up (someone who's been on bills for a while) gets the worst first
screen, and has no obvious way to fix it.

## Desired outcome

- A friend who signs up ends up seeing **everything they were already part of**, in one step, without
  hunting for links group by group.
- It stays safe: nobody can claim a name just by typing it. Someone who already has the books (Ann) vouches.
- It is explained simply in the help center (W7), because "where did my stuff go?" is exactly what people
  search for.

## How we plan to solve it (direction, not final)

1. **Ann invites the person, not a group.** On Bob's page in the People tab: **"Invite Bob to Evenly"**.
   It makes one link that covers every group and one-time bill where "Bob" appears (across her linked
   names, `person_links`).
2. **Bob opens it and signs in.** He joins all of those groups at once and becomes "Bob" in each, so his
   balances and history appear on his first screen.
3. **Anything left over** (a "Bob" in someone else's group) is picked up by the "Are these you?" offers in
   the unified-claims brief.
4. **Help article** "I just signed up and my expenses are missing" points at step 1: ask the friend who
   added you to send you their invite.

**Needs, before building:** a mock of the People entry point and Bob's landing screen; a new server RPC that
turns one link into "join these groups + claim this name in each" (with RLS); and a decision on what the
link does if Bob is already signed up under another name.
