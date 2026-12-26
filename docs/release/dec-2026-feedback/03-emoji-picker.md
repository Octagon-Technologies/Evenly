# Session 03 · Group emoji picker and LRU

Follow the common instructions and evidence index in `/Users/DaChelimo/Documents/TechWork/ShareCost/docs/release/dec-2026-feedback/README.md`. Use isolated `codex/dec21-emoji-picker` from latest main.

When creating a group or changing its emoji, selecting an emoji should update a stable row of recently used emojis. A new emoji replaces the least recently used preset in exactly its previous slot and animates into that slot. Picking another custom emoji should replace the next least recently used emoji, including repeated picks before leaving the screen. Presets that have recently been selected should be protected from eviction.

Current code already contains `EmojiDeck.use` in `ui/components/EvEmojiRecents.kt`, local persistence in `ui/navigation/RecentEmojis.kt`, and in `EvEmojiPicker.kt` a row derived from `recents.use(selected)`. The route records the pick on Save, so repeated selection within the same draft may recompute from the same original deck. Verify the exact behavior and animation lifecycle, including NewGroupSheet, GroupSettingsScreen and GroupSettingsRoute.

### Design first

Show three distinct mockups of a compact picker with the complete None/More/Open/Close states, category chips (Travel, Food, Home, Fun and other actual catalog categories), emoji grid and "Not here? Type any emoji" entry. Include the chosen emoji preview, keyboard-open state, 360dp width, light/dark contrast, and an animated example of two successive evictions. Let the owner choose the direction before changing Compose.

### Acceptance

- Preserve fixed slot positions, four recent emoji slots and no duplicates. A reselected emoji updates recency only. Starting from the default deck, choose a custom emoji, choose a second, use an existing favorite, and then choose another; the correct slot is evicted each time, and only that slot animates. None resets selection without occupying or evicting a slot.
- Preserve active selection independent of catalog open/close. Picking compound emoji, variant/skin-tone or joined glyph works in Android/iOS keyboards. No partial glyph in the slot or group name.
- Persist the agreed recency behavior across reopening the picker and app restart. Make explicit whether abandoned drafts affect persistent history (recommend keep draft LRU during interaction and persist on successful save, matching the existing design). Test save, cancel, malformed old recents, repeated picks and existing group edits.
- Match the approved mockup, accessible labels and suitable touch targets. The row remains usable at compact widths and larger system fonts.

Own `EvEmojiPicker.kt`, `EvEmojiRecents.kt`, `EvEmojiCatalog.kt`, `RecentEmojis.kt`, the emoji-related sections of NewGroupSheet/GroupSettingsScreen/GroupSettingsRoute, and the NewGroup route's recents handling in WiredScreens only. This is independent of auth and membership data. Evidence Recording A ~0:48–1:06.
