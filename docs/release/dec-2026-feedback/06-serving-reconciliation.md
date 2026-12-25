# Session 06 · Resolve invalid servings after quantity changes

Follow the common instructions and evidence index in `/Users/DaChelimo/Documents/TechWork/ShareCost/docs/release/dec-2026-feedback/README.md`. Use isolated `codex/dec21-serving-reconciliation` from latest main. Release-blocking correctness task, cross-platform. Start investigation and mockups now, then integrate shared server/editor changes after 01 and 04.

The owner assigned three Passion Juice servings, then changed the quantity to two. Change picks marked the item invalid. Inside the serving sheet only two allocated servings were shown and those looked valid, giving no clue which extra serving was still assigned or who needed redistribution. It is unclear what gets removed and what happens to the people on that serving. The user wants to decide the proper recovery UX before implementing.

### Verified leads and design work

- Screenshot 123442 and Recording B ~1:55–2:30 demonstrate the mismatch. `ui/screen/bill/BillClaimModels.kt`'s `servingSlots()` truncates rows once slots reach current quantity; `domain/expense/BillSplit.kt` detects overclaims. Inspect the web equivalent and the domain representation of claims/portions, server quantity-edit and save paths, split-version/merge rules and legacy portion IDs.
- Produce 2–3 concrete mockups for changing 3 → 2 when all 3 are assigned: (A) resolving which serving to remove at edit time, showing all assigned people and any pending reassignment, (B) a dedicated recovery state when a quantity reduction arrives remotely, showing original/remaining servings with explicit redistribution or unassign, and (C) a simpler variant that leaves excess claims visibly pending until the user fixes them. Recommend a consistent model across immediate and remote edits. Preserve data until the user chooses. Discuss how to handle a shared serving and a guest who was only on the removed serving.
- Seek the owner's decision on the reconciliation model before introducing a new persistence/claim contract. Use existing reversible/stale-safe operations wherever feasible.

### Acceptance

- Every impacted person remains visible after reducing quantity below assigned total; no hidden surplus row or arbitrary removal of paid/claimed history. Show what changed and a concrete recovery action. The user can reassign, unassign or restore quantity with an explicit result. If 3 → 2 and three people had one serving each, the result clearly accounts for all three and settles on exactly two servings only when resolved.
- Increasing quantity leaves the new servings visibly open. Unassigned and shared serving cases, overlapping/shared names, quantities with several units per row, existing legacy slot IDs, undo and retry all preserve correct claim math.
- Changes from web → mobile and mobile → web show the same claim validity and repair choices without leaving/reopening. Concurrent edit/claim is stale-safe and must not discard new picks; verify rejected/stale transitions and rollback.
- Kotlin and TypeScript keep identical subunit calculations, deterministic assignments and derived share totals. Test existing data, split versions, RLS, audit logs and payments/undo compatibility. Run domain parity vectors and the SQL bill-edit/merge tests that cover the changed path.

### Ownership

Own domain assignment reconciliation, BillSplit/AssignOrder if necessary, claim materialization and serving conflict sections of BillClaimModels/BillServingsSheet/BillAssignCard/BillAssignRoutes and web equivalent, targeted quantity-edit portions of BillEditScreen and web-claim SQL/gateway. 04 owns layout sizing, 05 owns scan state, 07 owns general web expense edit/add missing item and follows your agreed contract, 09 owns finish routing. Do not make unrelated changes to the calculation engine.
