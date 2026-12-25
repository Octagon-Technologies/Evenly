# Session 02 · Authentication, OTP and the Home handoff

Follow the common instructions and evidence index in `/Users/DaChelimo/Documents/TechWork/ShareCost/docs/release/dec-2026-feedback/README.md`. Use isolated `codex/dec21-auth-loading` from latest main. Fix the entire sign-in/sign-up journey on Android and iOS.

The email code should be effortless to use, Verify & sign in must stay visible with an animated "Verifying…" state, and there must be immediate feedback and a meaningful screen during sign-in and the initial group load. Make the entry terminology work for both new and existing accounts. Use the inspiration clip's smooth transition from email into OTP and animated verification with Evenly branding.

### Verified code leads

- `ui/screen/auth/SignInScreen.kt` already has Continue with Email; the email screen and provider buttons use sign-in wording.
- `MagicLinkScreen.kt` replaces the Verify button with a standalone `EvSpinner()` during verification. The field already has `ContentType.SmsOtpCode` semantics and handles pasted digits. `EvButton.kt` supports an in-place loading state, currently spinner only. Keep label and button dimensions visible and prevent double submits.
- `ui/navigation/WiredScreens.kt` MagicLinkRoute waits for `verifyEmailOtp` then `hasOnboardedProfile()`; the latter separately reads the server in `data/auth/SupabaseAuthSession.kt` and defaults false on failure. Trace auth mirror/session restoration, profile readiness and Home gate. `HomeGateRoute` Checking is an empty Box and `HomeScreen.kt` has an empty `HomeUiState.Loading` branch. These are concrete blank-state causes, while actual elapsed time still needs profiling.
- Onboarding exists: first-launch `WelcomeScreen` and new-account `OnboardingScreen` capture name/base currency and offer notification permission. `EvenlyNavHost.kt` routes email users based on profile readiness, whereas SignInRoute's onSignedIn currently goes to Home. Reconcile provider, magic-link and restored-session paths with intended onboarding.
- Recording A shows a debug OTP relay email. Inspect the production email template and actual release flow as well. Do not copy a test code or leak OTPs into logs, analytics or a public clipboard.

### Acceptance

- Use consistent "Continue with email", "Continue with Google", and "Continue with Apple" wording if the platform presentation complies with the official provider rules. Explain succinctly that the same entry works for creating or accessing an Evenly account. Preserve branded marks, proportions, visibility and accessible native behavior. Official Google and Apple guidance both permit Continue; verify exact custom-button compliance.
- Determine whether reliable email-client code autocopy is actually available on each supported platform. Implement supported platform OTP autofill/paste (including a native one-time-code field and a visible Paste code affordance if automatic fill is unavailable). Check current Android/iOS behavior with real email in commonly used clients. The app cannot arbitrarily make Gmail or Mail write the clipboard on message receipt. Do not weaken email verification, request inbox/notification-reading permissions, or send the secret to the requesting app before proof of possession. Preserve manual entry, magic link and resend with clear timeout/invalid feedback.
- Mock the email → OTP transition, busy verification, wrong-code retry and success handoff inspired by the reference at 0:03–0:05, 0:08–0:11, 0:12 and 0:16–0:20. Keep Evenly's own visual identity and make motion accessible/reduced-motion friendly.
- After Verify is tapped, the same button remains in place, displays spinner and Verifying…, is protected against double submission, and recovers if verification fails. Verification → navigation must never flash blank white.
- New user sees the existing onboarding exactly when needed; returning with no groups sees correct empty Home state only once absence is known; returning with groups sees cached groups promptly or a Home skeleton/loading state until actual data arrives. Returning profile lookup failure is retryable and must not be mistaken for a brand-new account. Test first-install existing account, offline/slow pull, cancellation, sign-out followed by different-account sign-in, provider-created account, returning OAuth, pending invite/bill link and app relaunch.
- Profile the critical path and report durations for send, verify, auth mirror/account gate, profile check, first visible Home, first actual groups. Eliminate avoidable serial network waits; keep membership security/account-deletion checks and cache isolation. No arbitrarily long delay or fake progress.

### Ownership and proof

Own auth screens, auth-only route blocks in WiredScreens/EvenlyNavHost, auth/platform integration, auth button presentation, HomeGate and Home loading UI and their focused tests. 01 owns shared sync/hydration transport, so exchange timing findings and rely on the shared API it delivers. 03 owns new-group blocks of WiredScreens. Provide before/after videos on Android (OTP) and iOS plus tests for all three destination states.

References: [Google branding guidelines](https://developers.google.com/identity/branding-guidelines), [Apple sign-in design](https://developer.apple.com/design/human-interface-guidelines/sign-in-with-apple), [Android clipboard access restrictions](https://developer.android.com/about/versions/10/privacy/changes#clipboard-data), [Android SMS retrieval scope](https://developer.android.com/identity/sms-retriever), and [Apple one-time-code autofill](https://developer.apple.com/documentation/authenticationservices/deliveredverificationcodesmanager).

App design references: `design/app-startup-feather-mockup.html`, `design/loading-skeletons-mockup.html`, and docs/features/auth-onboarding-polish.md. Evidence Recording A and animation inspiration.
