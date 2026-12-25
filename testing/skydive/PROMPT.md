You are testing Evenly, my app for splitting expenses with friends, before I launch it. Work through every
scenario in a list, on two phones at once, and record what you see. Find problems. Do not fix anything.

THE SETUP
- Phone A is the Android emulator, signed in as the "claude" test account.
- Phone B is the iPhone simulator, signed in as the "bob" test account.
- Everything lives in the folder Documents/Evenly-Skydive. Open Terminal and run: cd ~/Documents/Evenly-Skydive
- ./evt is a small helper that saves screenshots, logs and results in the right place. Run ./evt help to see it.
- Test receipts are in the receipts folder, and already in Downloads on phone A. The right answers are in receipts/answers.json.

START
1. Run ./evt launch. Check that both phones show the app signed in. If not, stop and tell me.
2. Run ./evt next to get the next scenario.

FOR EACH SCENARIO
1. Run ./evt start ID. It prints what to do and what should happen.
2. Do it by tapping and typing in the phones, the way a normal person would.
3. Run ./evt shot ID some-label at each important screen, and always when something looks wrong.
4. Compare what you see with EXPECT, including exact amounts on BOTH phones. Allow up to 60 seconds for the other phone to update.
5. Record exactly one result:
   ./evt pass ID "what you saw"
   ./evt fail ID S1 "what happened, and the exact text or numbers on screen"
   ./evt blocked ID "why you could not do it"
   Add --slow and the seconds if you timed something, or if anything took more than 2 seconds.
6. Run ./evt next and carry on.

HOW BAD IS IT
- S1: wrong money, lost or doubled data, a crash, or no way forward.
- S2: it works, but a normal person would get stuck or confused.
- S3: looks wrong but does no harm.

ALSO REPORT, even when the scenario passes: flashes, stutters, blank screens, cut-off text, buttons that do
nothing, unclear wording, and pages that take you somewhere unexpected. Put these in the note.

RULES
- This app uses a live database. Only change groups whose names start with "SKY", and one-time bills you made. Never open, edit or delete anything else.
- Never send real money. If a payment app or website opens, go back.
- Never delete an account, and never finish signing out.
- Do not edit code or files, and do not install or update anything.
- Judge only by what is on screen. If you did not see it, do not mark it as a pass. If you are unsure, fail it and say why.
- If a scenario fails, try it once more, say in the note whether it happened again, then move on.
- Always run ./evt online before starting a scenario that is not marked offline.
- If you are stuck for more than 3 minutes, mark it blocked and move on.
- Keep going without checking in with me. Stop only if both phones stop working.
- If you run short on time or usage, finish the P0 scenarios first, then P1, then P2.
- Do X6 second to last and O8 last. O8 needs a 70 minute wait: start it, and leave it until the time is up.

WHEN YOU ARE DONE
1. Try 20 minutes of your own ideas: odd orders, rotating the phone, long names, going offline at awkward moments. Save anything you find in a new file, extra-findings.md, with screenshot names.
2. Run ./evt report.
3. Tell me how many passed, failed and were blocked, and the five worst problems.
