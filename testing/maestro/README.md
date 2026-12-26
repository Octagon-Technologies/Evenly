# Repeatable app tests (no AI)

Needs a debug build on a running Android emulator: `maestro test testing/maestro`. Flows sign in as the debug test
account, which writes to production, so they only touch groups starting with "SKY".

| Flow | Checks |
|---|---|
| `launch-offline.yaml` | Opening the app with no internet |
| `expense-offline.yaml` | Adding an expense with no internet |
| `export-csv.yaml` | Export CSV opens the share sheet |
| `form-errors.yaml` | A group with no name says so, "All settled" shows, and Back keeps the chosen tab |
| `quick-taps.yaml` | Double-tapping Back or a group neither blanks the app nor opens it twice |

`export-csv`, `form-errors` and `quick-taps` need a group called "SKY Offline check" with only settled expenses, one of them "Snack".
