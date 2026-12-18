# Pull to refresh

**Status:** built, Android verified; iOS compile and both simulators not yet run
**Owner agent/session:** Claude Code session on `claude/beautiful-mayer-rmzv3q`
**Mockup:** none. It is the platform's standard gesture with the stock Material indicator in brand blue;
the owner chose to skip a mock.

---

## 1. Behavior brief

**Problem.** When a screen looks out of date (a friend's claim or payment hasn't shown up), there is no
way to ask for the latest. The app syncs on launch, on the realtime signal and every 60s, but a person
looking at a wrong number can only wait.

**User outcome.** Pull down on a group's Expenses, Balances or Overview tab, an expense's details, or a
bill's "Assign the items" page, and the app fetches everything from the server again.

**Non-goals.**
- No per-group pull. A refresh is a full `SyncEngine.syncNow`: it pushes local edits, then pulls every
  group. The parallel pull (`fetchLedger`) made that ~0.5s for 6 groups, close to one group's cost.
- No "hard refresh" that wipes the local cache. A pull keeps the newer copy on a last-write-wins
  conflict (`keepNewer`), never overwrites an unsynced expense edit, recomputes an itemized bill's shares
  on the device, and never removes a local row the server lacks. So refresh fixes "this phone missed an
  update", not "this phone holds wrong data that looks newer".
- Home, People and the other screens are unchanged.

**Platforms and systems affected.** Android and iOS; `data/` (`HydrationTracker.refresh`) and `ui/`.

---

## 2. Acceptance criteria

- Given one of the five screens is scrolled to the top, when the person pulls down past the threshold,
  then a brand-blue spinner appears under the top bar and a full sync runs over the network.
- Given the sync finishes, then the spinner goes (after at least 400ms) and the screen shows what
  landed, through the normal Room flows.
- Given the sync fails, then a toast under the spinner says "Couldn't refresh. Check your connection and
  try again." (network) or "Couldn't refresh. Try again in a moment." (anything else), for 3 seconds.
- Given the person leaves the screen mid-refresh, then the sync still finishes.
- Given a refresh is spinning, when they pull again, then nothing new starts.

| State | Expected behavior |
| --- | --- |
| Empty (no data yet) | Still pullable: Expenses' empty states are list items; Balances' "All settled here" scrolls |
| Loading | Expense details' skeleton is not pullable; it resolves on its own |
| Error (server rejected) | "Couldn't refresh. Try again in a moment." |
| Offline / queued | "Couldn't refresh. Check your connection and try again." Local edits stay queued |
| Signed out / no sync engine | The pull does nothing |
| Stale local vs newer server row | `keepNewer` decides, as in every pull |

---

## 3. Constraints

- Screens stay DI-free: `SyncRefresh` (route level, `ui/navigation/SyncRefresh.kt`) does the wiring;
  `EvPullToRefresh` (`ui/components/`) is the plain component.
- The wrapped screen must scroll, empty states included, or it cannot be pulled.
- An open bottom sheet takes a downward pull for itself (`rememberSheetSwipe`), so pulling inside a
  sheet never refreshes the screen behind it.

---

## 4. Test plan

| Criterion | Proof |
| --- | --- |
| Sync result reaches the screen | `HydrationTrackerTest.refreshReturnsTheSyncResult` |
| Leaving the screen does not cancel the sync | `HydrationTrackerTest.leavingTheScreenDoesNotCancelARefreshHalfWay` |
| No sync engine is a no-op | `HydrationTrackerTest.refreshWithoutASyncEngineIsOk` |
| Failure copy | `SyncRefreshTest` |
| Gesture, spinner position, toast | Manual, on the iOS simulator and an Android device. **Not yet done.** |
