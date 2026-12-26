# End-to-end test kit

An AI tester (written for OpenAI's Skydive) walks `scenarios.csv` on an Android emulator and an iPhone simulator.

- `evt setup <sim-udid>` creates the run folder at `~/Documents/Evenly-Skydive`. Re-running keeps existing results. `EVT_DIR` changes the folder.
- `PROMPT.md` is what to paste to the tester.
- `make_receipts.py` redraws `receipts/` and `answers.json`, the known right answer for each one.
- Only phone A goes offline. The simulator shares the Mac's network, and so does the tester.
- Both test accounts write to the production database, which is why every test group starts with "SKY".

Scenarios that pass and never change belong in `testing/maestro/`, which runs with no AI.
