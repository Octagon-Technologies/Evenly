# iOS release — archive and TestFlight

Companion to `../RELEASE_SIGNING.md` (Android). Signing team is `3VC8F74G23`, bundle id
`app.splitevenly`, automatic signing.

## Version numbers

Both live in `Configuration/Config.xcconfig`:

| Key | Meaning | Rule |
|---|---|---|
| `MARKETING_VERSION` | the "1.0" users see | bump per release |
| `CURRENT_PROJECT_VERSION` | build number | **must strictly increase per upload**; App Store Connect rejects a reused pair |

Keep these in step with `versionCode`/`versionName` in `../androidApp/build.gradle.kts` so a bug report's
version number means the same thing on both platforms.

## Archive

The heavy part is not Xcode, it is `:shared:linkReleaseFrameworkIosArm64` — device arm64 in opt mode,
several times slower and far more memory-hungry than any simulator build. Prove it links on its own
before spending an archive on it:

```bash
./gradlew -p code -Dorg.gradle.jvmargs=-Xmx6g :shared:linkReleaseFrameworkIosArm64
```

Then archive. `-allowProvisioningUpdates` lets Xcode fetch/renew the profile rather than failing:

```bash
cd code/iosApp
xcodebuild -project iosApp.xcodeproj -scheme iosApp -configuration Release \
  -destination 'generic/platform=iOS' -allowProvisioningUpdates \
  -archivePath build/Evenly.xcarchive archive
```

Or Xcode → **Product → Destination → Any iOS Device** → **Product → Archive**. Same thing; the Organizer
window it opens is the easiest path to upload.

## Upload to TestFlight

From the Organizer: **Distribute App → App Store Connect → Upload**.

From the CLI you need an export step first, then `altool`/`notarytool`. The Organizer is less fuss for a
one-off; wire the CLI path only when there is CI to run it.

**Before the first upload ever succeeds**, the app record must exist: App Store Connect → **My Apps → +
→ New App**, bundle id `app.splitevenly`. Creating it is a one-time manual step and cannot be done from
this repo.

## App Review sign-in

Reviewers cannot read an emailed code, so `REVIEW_DEMO_EMAIL` (`trial@split-evenly.app`) signs in with a
password. It is the only address the form shows a password field for, on every build. In App Store Connect →
the version → **App Review Information**, tick **Sign-in required**, enter that email and its password, and
paste this into **Notes**:

> Tap Continue with email and type the demo email. A Password field appears under it. Enter the password and
> tap Sign in. No email code is needed. The account already has sample groups and expenses.

Before each submission, sign in with it on a release build and check its groups still have expenses. The
password is not in this repo; reset it in Supabase → Authentication → Users.

## App Privacy answers

App Store Connect -> **App Privacy** must match `PrivacyInfo.xcprivacy` and `web/src/marketing/Privacy.svelte`.
Change all three together. Answer **No** to tracking for every type.

| Type | What it is here | Linked | Purpose |
| --- | --- | --- | --- |
| Name, Email Address, User ID | Account and profile | Yes | App functionality |
| Other User Contact Info | Payment handles (a Zelle one can be a phone number) | Yes | App functionality |
| Photos or Videos | Receipts and payment screenshots; scans also go to Anthropic | Yes | App functionality |
| Other Financial Info | Expenses, balances, who owes whom | Yes | App functionality |
| Other User Content | Group names, expense titles, items | Yes | App functionality |
| Customer Support | Feedback form | Yes | App functionality |
| Device ID | Push token | Yes | App functionality |
| Product Interaction | PostHog events, under a random ID | No | Analytics |
| Other Usage Data | PostHog recordings, without names or amounts | No | Analytics |
| Crash Data | Crashlytics | No | App functionality |

## Things that block a TestFlight build, in the order they bite

1. **Unsigned / wrong team** — automatic signing with team `3VC8F74G23`; the Apple ID running Xcode must
   be a member of it.
2. **No App Store Connect record** for `app.splitevenly` (see above).
3. **Reused `CURRENT_PROJECT_VERSION`** — always bump.
4. **Export compliance.** Pre-answered: `ITSAppUsesNonExemptEncryption=false` in `Info.plist`, accurate
   because the app's only crypto is HTTPS/TLS plus the OS keychain. Without that key every build parks
   in "Missing Compliance" until answered by hand.
5. **Entitlements the App ID does not have.** Adding e.g. `aps-environment` to
   `iosApp/iosApp.entitlements` by hand, without enabling Push Notifications on the App ID, breaks
   automatic signing. Use Xcode's *Signing & Capabilities* tab, which does both. See `PUSH_SETUP.md` §3.

## Device family

`TARGETED_DEVICE_FAMILY = 1`: iPhone only. iPads still run it in compatibility mode, and reviewers may use one.
Universal needs iPad screenshots and a popover anchor on every `UIActivityViewController`
(`PlatformShare.ios.kt`), which otherwise crashes there. App Store Connect does not allow dropping iPad once a
universal version has shipped.

## Deployment target

`IPHONEOS_DEPLOYMENT_TARGET = 18.2` in `project.pbxproj` — the Xcode 16.2 template default, not a
product decision, and it disagrees with the root `AGENTS.md`, which says iOS 16. At 18.2 the app will not
install on any device that cannot run iOS 18.2, which excludes iPhone X and older outright and every user
who has not updated. Lower it deliberately (and re-run the Release link plus a device smoke test) or
change the root `AGENTS.md` to say 18.2 — but do not leave the two disagreeing.

## Note: the scheme is not shared

There is no `iosApp.xcodeproj/xcshareddata/xcschemes/iosApp.xcscheme`; Xcode autocreates the scheme
per-user, so it works locally but a fresh clone or CI runner has no scheme to build. Tick **Manage
Schemes → Shared** and commit the result before wiring up CI.
