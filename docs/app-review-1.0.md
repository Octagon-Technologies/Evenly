# App Review reply, Evenly 1.0

Answers Apple's 2.1 "Information Needed" message of 2026-12-28. Use the same text in two places in App Store
Connect: the reply to the message, and App Review Information > Notes.

## Before sending

- [ ] Release the report and block change first: server SQL, then the `push-notify` and `feedback` functions, then a new
      build in App Store Connect (`docs/features/report-and-block.md`). This reply describes that build, not the first one.
- [ ] Send a test report and check the email reaches `feedback@split-evenly.app`. We promise an answer within 24 hours.
- [ ] Replace `[PASSWORD]`. Do not save the real password in this repo.
- [ ] Sign in as `trial@split-evenly.app` on the submitted build and check its groups open.
- [ ] Attach the recording to the reply, and add it as an attachment in App Review Information.
- [ ] Check that "Sign-in required" is ticked with the same email and password.

## Text to paste

```text
Hello, thank you for the review. Here is the information you asked for.

1. SCREEN RECORDING
Attached. It was captured on a physical iPhone and starts with launching the app. It shows account registration, the main flow, account deletion and login.

2. PURPOSE AND AUDIENCE
Evenly helps friends, roommates and travel groups split shared costs. People often lose track of who paid for what, and restaurant bills are hard to divide when everyone ordered something different. In Evenly, a group records its expenses, splits them evenly, by percentage or by receipt item, and sees who owes whom. Evenly does not hold or move money. People pay each other outside the app and record the payment in Evenly.

3. HOW TO ACCESS THE APP
Email: trial@split-evenly.app
Password: [PASSWORD]
- Tap "Continue with email" and type the email above. A Password field then appears. Enter the password and tap "Sign in". No email code is needed for this account.
- The account already has sample groups with expenses. Open "Apartment 4B" and use the Expenses, Balances and Overview tabs.
- To add an expense, open a group and tap "Add expense". You can type an amount, or add a receipt with Camera, Photos or File. Any restaurant receipt photo works. The app asks permission before a receipt is read by AI.
- To delete an account: Settings > Account > Delete account. The user is signed out at once and the account is removed after 30 days. Signing in during that time lets the user cancel. Please use a new account to test this, so the demo account stays available.

User content: groups are joined by invitation. The iOS app has no public feed, no user search, no chat and no comments. (Guests who open a group link on our website can leave a comment on an expense there; these are not shown in the app.) Group members see each other's names, payment usernames, expenses, and the receipt and payment photos added to that group. A member can delete an expense, remove a person from the group (Group settings > Members), or leave the group. 
- Report: open a bill someone else added and tap "..." > Report this bill, tap the flag on a photo, or tap a person in Group settings > Members. Reports reach our team by email and we review them within 24 hours.
- Block: the same "..." menu or member sheet. Their bill names and photos are hidden and their notifications stop. Undo in Settings > Privacy > Blocked people.

4. EXTERNAL SERVICES
- Supabase: database, sign-in and photo storage
- Sign in with Apple and Google Sign-In: optional sign-in methods
- Anthropic (Claude AI): reads receipt photos, only after the user allows it
- Google Firebase: push notifications (with Apple Push Notification service) and crash reports
- PostHog: usage analytics
- Resend: sign-in code emails, and report alerts to our team
- ExchangeRate-API (open.er-api.com): currency exchange rates
- Vercel: hosts split-evenly.app, including the pages opened by invite and bill links
- Venmo, Cash App and PayPal: the app can open these so a user can pay a friend. Evenly does not process the payment. Zelle details can only be copied.

5. REGIONAL DIFFERENCES
The features and content are the same in all regions, and the interface is in English. There is one difference: in the EU, the EEA and Canada, usage analytics are off until the user agrees. Elsewhere they are on and can be turned off in Settings. Venmo, Cash App and Zelle depend on those services being available in the user's country.

6. REGULATED INDUSTRY OR PROTECTED MATERIAL
Not applicable. Evenly is a record-keeping tool. It does not hold funds, transfer money, lend, or give financial advice, and it includes no protected third-party material.

7. IN-APP PURCHASE
None. The app is free, with no in-app purchases, subscriptions or paid features.
```

## Recording script

Record on a real iPhone running the newest iOS, using the submitted build (from TestFlight, not Xcode). Use a new
email address you can read, turn on Do Not Disturb, and delete Evenly first so it opens as a new install.

1. Start Screen Recording from Control Center, then tap the Evenly icon.
2. Swipe through the welcome slides and tap **Get started**.
3. **Registration:** Continue with email, type the new address, enter the emailed code, type a name.
4. **Group:** Start a trip group, name it, **Create group**. Show the invite link card.
5. **Typed expense:** Add expense, type a title and amount, add a person by name, split Evenly, save.
6. **Receipt:** Add expense, Photos, pick a restaurant receipt. Pause on "Read receipts with AI?", tap **Allow**, and
   let it fill in. Choose By items, save, and assign a few items.
7. **Balances:** open Balances, record a payment, and show the balance change.
8. **Report:** open a bill that *someone else* added (sign in as an account that shares a group with a second account),
   tap **⋯**, **Report this bill**, pick a reason, **Send report**. Pause on "Report sent". Then open a photo they
   added and show the flag button.
9. **Block:** tap **Block**, pause on what it does, confirm, and go back to the list to show "Hidden bill". Then show
   Settings, **Blocked people**, and tap **Unblock**. In Group settings, tap a member to show Report, Block and Remove.
10. **Deletion:** Settings, **Delete account**. Pause so the message can be read, then tap **Delete**.
11. **Login:** sign in again with the same email. Show "Account scheduled for deletion", then tap **Sign out**.
12. Stop recording and watch it once for private notifications or details.

There are no purchases to show.
