# Authentication, OTP and the Home handoff

**Status:** implementation and requested Gradle checks complete. Owner simulator review and commit pending.
**Owner agent/session:** December release feedback 02
**Approved design:** `design/handoff/dec21/README.md` §2, `signin/`, and the Sign in tab in `mockups.html`.

## 1. Behavior brief

A new or returning user can continue with email, Google or Apple, complete verification and reach the
correct account screen without wondering whether the app is still responding. A first pull cannot
display an empty account until the server has confirmed it, and a failed profile request cannot send a
returning user through setup.

**User outcome.** Enter or paste an email code (or use its sign-in link), receive immediate feedback,
then land in profile setup or the existing account's groups.

**Scope.** Android and iOS auth UI, provider callbacks, account admission/profile decision, pending
deletion gate, Home loading rendering and focused tests. Session 01 owns sync/hydration transport.

## 2. Acceptance criteria

- The same account-entry screen serves new and returning users, with compliant provider marks.
- Email sending and verification are visibly busy in place, resist duplicate submits and recover with
  actionable errors. Back, resend and manual code entry work.
- Six visible code boxes share one Compose numeric input with the OTP autofill hint and an explicit Paste code action.
  Codes are 6 digits (hosted emails checked 2026-12-25). Native Mail suggestions and autofill behavior require
  device verification. No inbox-reading is added.
- **The sixth digit verifies by itself** (owner, 2026-12-25), however it got there: typed, pasted, autofilled or
  fixed. Verify stays as the retry after a network failure.
- **A rejected code stays editable.** The keyboard stays up on the last box; backspace clears only that digit, and
  tapping any box fixes that one without moving the others.
- **A code copied while the app was away is used on return** (`CopiedCodeEffect`). The clipboard is read only if
  something new was copied since the code step opened and the OS says it may be a code, and at most once per copy.
  iOS asks "Allow Paste" first; Android 12+ shows its own toast.
- Email verification, the link, either provider, restored sessions and debug sign-in use a common
  account decision. A confirmed new account sees setup; a confirmed existing account sees Home.
- Previously completed profiles survive offline relaunch; a failed first-install profile lookup yields
  retry, never a false new-account decision. Pending account deletion is checked and its existing
  cancel/sign-out workflow is preserved. Pending group/bill links wait for account readiness.
- Local groups display as soon as available. Empty Room after admission shows loading until the
  hydration tracker returns Ready or Failed. Real emptiness shows the existing welcome.
- Record non-identifying timings for send, OTP exchange, cache admission and profile decision,
  visible Home and actual groups.

| State | Expected behavior |
| --- | --- |
| Send/verify in progress | Same button dimensions, animation and label; other submits blocked |
| Invalid/expired code | Inline error with retry and resend |
| Letter or partial code | Normalized input, verify tap explains the missing code |
| Account checking | Branded progress with no blank frame |
| Unknown profile | Retryable account screen |
| Empty cache and pulling | Loading rows; no empty welcome |
| Empty cache and failed pull | Existing retry state with offline copy |
| Cached rows | Content even during refresh |
| Pending deletion / different cache owner | Existing account safety decisions respected |

## 3. Constraints

- No production database or template changes without rollout approval.
- Existing profile sentinel is the display name `You`. The schema has no explicit completed-onboarding
  flag. New provider accounts must preserve the uncompleted sentinel until setup succeeds, with
  provider name offered as a prefilling hint when available. Existing profiles remain compatible.
- Keep Room mirroring and cache admission order, sign-out fencing and pending-deletion check.
- OTP, email address, access tokens and invite tokens never enter timing logs.
- Reduced motion uses platform settings. The approved success animation completes in about 0.9 seconds.
- Coordinate Session 01's transport changes; use its hydration readiness contract.

## 4. Test plan

| Criterion | Proof |
| --- | --- |
| New / returning / unknown account, deletion priority | Focused common tests |
| Verify and resend, duplicate/cancellation handling, pasted 6–8 digits | Common tests and Android manual path |
| Welcome, OTP, verifying, failure and successful handoff | Android/iOS simulator run and recording |
| Provider/magic link, pending invite/bill, relaunch | Navigation checks and manual real-client tests |
| Cache isolation | Existing sync transport tests and different-account scenario |
| Empty / loading / cached / offline groups | Existing Home state tests and simulator |
| Design parity, accessibility and reduced motion | Design catalog check and ux-firsttimer walkthrough |

Run from `code/`:
- `./gradlew :shared:compileAndroidMain`
- `./gradlew :shared:compileKotlinIosSimulatorArm64`
- `./gradlew :shared:testAndroidHostTest`

Claude owns the simulator run, iOS tests, APK build, and commit for this handoff.

## 5. Scout findings before implementation

- Base `43f18e0` is published origin/main (ahead of local main `4ef9d71`).
- `SignInScreen` labels email Continue but providers Sign in; provider buttons are custom branded
  rows. Email input title and OTP copy are sign-in oriented.
- `MagicLinkScreen` changes its verification button into a standalone spinner and immediately
  clears focus, whose removal of the keyboard shifts content. It has a numeric field, manual paste
  via the platform context menu, normalization and SmsOtpCode semantics. Android autofill service
  can use that hint, but SMS Retriever is limited to SMS. Apple's supported OTP text input is
  UITextField with the one-time-code content type; code insertion from Mail depends on iOS/client.
- `MagicLinkRoute` awaits OTP then separately invokes `hasOnboardedProfile`. It has no session
  observer for following a magic link while the email route is visible. Resend is unguarded. It
  swallows verification failures into a generic code error including account admission failures.
- `SupabaseAuthSession.mirrorCurrentUser` admits the cache, selects the entire server profile on
  a fresh install, seeds only on confirmed absence, publishes currentUserId, and asynchronously
  starts sync. OTP/provider token exchanges can race the session-status collector and both invoke
  mirror/admission/startup sync. The second `hasOnboardedProfile` fetch duplicates the profile read
  and collapses failure into false. Provider name seeded as a real display name can also cause a
  fresh OAuth account to appear onboarded. Use one account decision from available mirror evidence.
- `HomeGateViewModel` asks the server separately about pending deletion; its Checking branch paints
  an empty page. The route-scoped decision must survive navigation back to Home.
- `HomeScreen` explicitly leaves Loading blank. Its ViewModel already uses local rows first and
  consults HydrationTracker before showing a genuine empty state. Transport changes are outside 02.
- `EvenlyNavHost` sends providers/restored users directly to Home; email takes a different route.
  Pending invite / bill watchers only check known auth routes and can currently jump over Home's
  account gate. Gate completion needs to be part of navigation readiness.
- Repository email templates already include a token and a confirmation URL. The hosted templates
  need read-only inspection / real delivery verification. Recording A is a debug relay and is
  evidence of the UI, not production mail delivery.
- Recording A (~29 seconds submitted; shell visible by ~31 seconds, no content through ~37 seconds)
  confirms a visible post-auth blank interval of at least six seconds in the sampled frames. Exact
  network time segments are unmeasured. Reference motion at 4s, 9s, 13s and 19s shows transition,
  looping verification, error recovery and success.
- Official guides: [Google provider branding](https://developers.google.com/identity/branding-guidelines),
  [Apple sign-in HIG](https://developer.apple.com/design/human-interface-guidelines/sign-in-with-apple),
  [iOS input traits](https://developer.apple.com/documentation/security/enabling-password-autofill-on-a-text-input-view),
  [Android clipboard restrictions](https://developer.android.com/about/versions/10/privacy/changes#clipboard-data),
  [SMS-only retrieval](https://developer.android.com/identity/sms-retriever).

## 6. Slices

- [x] Account readiness and common destination, preserving data safety.
- [x] Approved email/provider/loading screens, code states, paste, and reduced-motion behavior.
- [x] Focused account and OTP regression tests, and non-identifying timing instrumentation.
- [x] Both-target verification and Android host test results.
- [ ] Owner simulator walkthrough, real-provider and OTP delivery checks, and commit.

## 7. Completion report

- The shared navigation gate observes admitted sessions and uses `accountStatus()` for email OTP,
  magic link, Google, Apple, restored sessions, and debug launch. Pending deletion takes priority,
  unknown profiles offer retry, and pending links wait until the account can enter Home. Completed
  local profiles retain offline access. Native Apple suggestions are published before the session
  becomes visible to navigation.
- The session mirror serializes admission and profile lookup. A fresh mirror result is consumed once
  by the gate. Duplicate session events do not repeat cache admission or startup sync.
- The approved start and email screens use six code boxes, option B styling, explicit paste and
  resend, a short-code shake, envelope arrival, a feather ring while checking, and a traced success
  check. Verify and resend share a submission guard.
- Home renders three group skeleton cards while its existing hydration state is Loading. The
  existing content, empty and failure branches handle all other states.
- Cold walkthrough by reading the approved designs and Compose flow (Sam, signing in to see the
  groups): email entry, send, type or paste, verify, then setup or Home. Invalid input stays actionable;
  wrong codes can be replaced or resent; unknown profile allows retry or sign-out. The new strings
  were checked against the UX jargon blocklist. Device walkthrough and visual confirmation remain.
- The earlier plan proposed a native iOS one-time-code field. This implementation uses the shared
  Compose input and OTP semantics. Confirm Mail suggestions and keyboard behavior on the simulator.
- No production project calls or server changes were made.
- Design catalog updates and runtime timing measurements are deferred to the owner review within
  the handoff's file and verification scope.

### Verification

| Command from `code/` | Result |
| --- | --- |
| `./gradlew :shared:compileAndroidMain` | Pass on retry |
| `./gradlew :shared:compileKotlinIosSimulatorArm64` | Pass on retry |
| `./gradlew :shared:testAndroidHostTest` | Pass, 538 tests, zero failures or skips |

JDK 17 was selected for all checks. The default Gradle daemon hit a sandbox permission error opening
`code/.gradle/9.1.0/fileHashes/fileHashes.lock`. Both compiles passed with
`--no-daemon -Pkotlin.compiler.execution.strategy=in-process`. The Android host suite passed with
Gradle's Kotlin compiler fallback after a daemon marker permission error. All tasks reported the
existing `generatePostHogConfig` configuration-cache issue and exited successfully.

The 11 `AccountStatusTest` cases cover profile sentinel handling, account decisions across email and
provider stub paths, Apple name prefilling, offline and pending-deletion priority, code replacement,
six-box display of longer codes, and shared verify/resend busy-state eligibility. The existing
`EmailOtpTest` and all 14 `HydrationTrackerTest` cases also passed. Real provider callbacks, account
admission under a live session race, UI interactions, and animation rendering need simulator review.

All source changes remain uncommitted and within the handoff file scope.
