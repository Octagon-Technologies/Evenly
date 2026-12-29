# Group joining and live roster

**Status:** mobile implementation and requested Gradle verification complete, Claude simulator review pending (`codex/dec21-group-joining`)
**Owner agent/session:** December release feedback 01
**Approved mockup:** `design/handoff/dec21/README.md` section 1, `design/handoff/dec21/join/`, and the Join a group tab in `design/handoff/dec21/mockups.html`

## 1. Behavior brief

A new guest opening a group invite sees the group but cannot see the members or reliably identify their previous name. Joining can wait for a full sync and then present a partial group as complete. Members added concurrently through the web and mobile entry points can duplicate each other.

An invited guest can confirm the group and their existing or new identity, see timely join acknowledgement and the complete roster, and resolve overlapping member additions without losing history.

Android, iOS, Supabase and web member creation are affected (data, domain, UI and RPCs). Preserve existing group membership roles, identity confirmation, claim undo and first-claim-wins, and combine-people behavior.

## 2. Acceptance criteria

- Authenticated valid invite displays the active roster and unclaimed identities, including accurate name evidence, before joining.
- Preview, back and cancel write no membership or claim. Explicit confirmation joins or resumes the existing membership. A stale or invalid link cannot grant membership.
- A server-accepted membership is acknowledged independently of the full ledger read. An incomplete group shows progress or retry, never a falsely empty expense or solo-member state.
- An existing name selection keeps its previous expense and payment history. Contested claims use first-claim-wins and display the outcome.
- Web and mobile name creation share authoritative normalized-name checks, including concurrent writes; local queued names and their ledger references remain intact when reconciliation is required.
- Active group roster updates propagate into the already-open group and participant picker; distinguish genuinely separate people by a more specific name.
- Standalone Claim a name uses Back and clear selection/none actions.

| State | Expected behavior |
| --- | --- |
| Loading | Visible preview or hydration progress |
| Error | Retry or request a current invite |
| Offline / queued | Existing cached group remains usable; joining a new group requires authorization; queued names retain their identities and ledger references |
| Unauthorized or changed invite | No membership written |
| Concurrent same-name creation | Existing person offered, no silent merge |
| Already active | Open current group promptly |
| Previously left | Rejoin via valid link, preserving membership identity |

## 3. Constraints

- One realtime doorbell, soft deletion, no PII beyond the narrow invite-scoped roster and pickable-name evidence.
- Additive RPCs, existing invite name-only RPC unchanged. Deploy server first after approval.
- Claims keep their explicit money confirmation, first-claim-wins and undo delay. Do not start a local history merge before the authorized ledger lands.
- Existing same-name rows keep their IDs and history; combine-people is the deliberate resolution.

## 4. Test plan

| Criterion | Proof |
| --- | --- |
| Preview scope, stale link, formerly left, concurrent join | SQL regression in local DB and test fixtures |
| Hydration completion scoped to authorized fetched groups | Hydration tracker and transport tests |
| Name race / offline collision | Server transaction tests and client regression |
| Joining and member preview UI | iOS simulator, Android compilation and tests |
| Live roster and picker | Two-account smoke test with web member addition |
| Existing claim path and undo | Coordinator tests and cold UX walk |

## 5. Scout findings

- `JoinRoute` resolves an ordinary invite to a group via `findGroupByToken`, then builds the roster and unclaimed checklist from local Room streams. The ordinary token RPC returns a group only; a fresh account has no authorized local members and so takes the empty-name branch. Preview errors are also collapsed to null.
- `GroupRepositoryImpl.joinByToken` writes membership locally and waits on a full push and pull through `HydrationTracker.retry`, which discards the sync result. The client can report success even after an unsuccessful membership push. The published base parallelizes the ledger queries, but the join still blocks on the entire account.
- `SyncEngine.pull` scopes all group reads by the active memberships it retrieves on every pull. There is no timestamp cursor excluding older roster rows. The readiness tracker clears every pending group present when a successful pull began, even when membership RLS excluded that group. This can turn a partial cache into a false empty state.
- `GroupOverviewTab` and group roster UI derive the number of members from Room; the expense route already observes group readiness. Roster/overview need the same gate.
- `addPlaceholder` checks only local members. Existing web RPCs `create_web_placeholder` and `add_web_group_name` use a shared per-group normalized-name advisory lock; the mobile bulk users/members upserts bypass it.
- `SyncManager` subscribes to one doorbell and falls back to 60-second full sync. The realtime loop currently exits on a failing subscription. Need recoverable subscription and a catch-up pull when subscribed.
- The existing coordinator uses a server first-claim-wins guard followed by a local ledger merge, making full ledger availability important before claim commit.

## Shared contracts and review status

- Session 02: existing `HydrationTracker.observeUserReadiness` / `refresh` APIs are unchanged. A joined-group failure now remains scoped to that group rather than resetting the Home readiness. The join gate uses `observePendingGroup(groupId)`; `refreshDetached(userId)` performs an account-fenced pull after server confirmation.
- **Superseded 2026-12-29:** `addPlaceholder` no longer calls the server, because it waited behind any running sync. Every typed name now takes the offline path below: saved locally at once, with a review suffix if another device took the name first.
- Session 04 (historical): `GroupRepository.addPlaceholder` retained `AppResult<Member>`. An authoritative name conflict returns `AppError.Validation` with `fieldErrors["name"] == Duplicate`; the server-returned existing member and display name have been landed in Room, so read `observeMembers(groupId)` again and offer that existing ID. Existing online success returns the newly created member. Local network failure can queue the proposed ID offline.
- An offline collision receives a distinct review suffix from the server with unchanged identity and ledger references. The existing Combine people feature is the deliberate resolution path.
- The invite preview and name history RPCs are read-only. The initial preview carries roster names and typed-name summaries. The idempotent membership confirmation RPC starts a separate pull after server acknowledgement. The join route uses `previewInvite`, `inviteClaimPreview` and `confirmInvite`.
- Recorded baseline: Recording C is 46.103 seconds long. Joining was already active at the first recorded frame and remains visible at approximately 13 seconds. Mobile displays “Just you” at approximately 22 seconds and again at the end while the web roster shows several participants including duplicate Steve. The recording does not establish pre-tap preview latency or exact join acknowledgement.

## 6. Slices

- [x] Narrow authoritative invite preview and confirmed membership (data/RPC).
- [x] Group readiness, pull coverage and realtime reconnect (data).
- [x] Mobile/web duplicate write coordination and offline reconciliation (data/RPC).
- [x] Approved join/claim UI, including the exclusive new-member choice, one-card money review, loading/error states and standalone Claim a name.
- [x] Immediate group landing with a read-only server-preview roster, join acknowledgement and expense skeletons until hydration. Gate the overview and editable roster until ready.
- [x] Join route state tests for validation, new member, one/multiple names, cancellation, offline/expired links, stale candidates, already-active members, repeated taps and mixed currencies.
- [x] Android and iOS simulator target compilation and Android host tests.
- [ ] Claude simulator UX review, iOS tests and Android APK verification.

## 7. Completion report

**Earlier backend verification (reported in the recovered handoff):** Android and iOS simulator target compiles green; Android debug APK built; 529 Android host tests and 834 iOS simulator tests passed with zero failures, errors or skips. Local PostgreSQL 16 (separate throwaway instance with Supabase auth/storage stubs and test grants) loaded the complete schema. Invite/membership SQL, existing membership guard, two-direction mobile/web create races, and two-claimer race passed. Rollback revoked the new APIs and retained the old resolver and membership rows. Test output is under `code/build/dec21-01-test/`.

**December 22 mobile implementation:** Restored the mobile/data/test portions of the handoff patch. The server SQL portion was excluded under the handoff's Supabase scope restriction. The join screen renders the server roster before membership, allows a mutually exclusive new-member choice, and fetches the money for selected identities before confirming. The review has one total section, with separate amounts for distinct currencies, and preserves payer history. The group opens on acknowledged membership, carries the roster preview across navigation, exposes the existing claim Undo window, and waits for the authorized pull before showing the normal tabs. A failed pull keeps the group open with a retry action.

**Final Gradle verification (December 22):**

- `./gradlew :shared:compileAndroidMain` passed.
- `./gradlew :shared:compileKotlinIosSimulatorArm64` passed.
- `./gradlew :shared:testAndroidHostTest` passed with 541 tests, zero failures, errors or skips, including 12 join route tests.

JDK 17, single-use Gradle daemon and in-process Kotlin compiler were used for the final checks. The existing `generatePostHogConfig` configuration-cache serialization warning caused the cache entry to be discarded after successful builds.

**Cold UX review:** Reviewed the approved screens and implementation against `ux-firsttimer` in build-time mode. A new member takes two taps after opening the preview. A single-name join takes three, and a two-name join takes four. The money review, unanswered-choice feedback, Back path and expense failure/retry are explicit. Simulator validation remains assigned to Claude, including small screens, the actual sheet motion, roster handover and the loading-to-ready transition.

**Still pending:** simulator UX review, iOS tests and Android APK verification by Claude, full local Supabase/Realtime two-client journey, comparable mobile before/after latency and commit. No hosted operations were performed in this handoff. The design-system check found that `design/system/dist/index.html` and `design/system/dist/styles.css` are missing from this checkout.

**Rollout order:** apply `20261221_mobile_group_invite.sql`, `20261221_claim_placeholder_target_guard.sql`, and `20261221_member_name_write.sql` before delivering the new client. Reverse the new contracts only after reverting the corresponding client. Separate owner approval is required for the hosted migrations and final merge.
