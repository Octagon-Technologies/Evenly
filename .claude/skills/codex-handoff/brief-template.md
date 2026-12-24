# Handoff: <feature title>

## Codex run
model: gpt-6.2-sol  (anything else only with the owner's explicit yes; see "Choosing the model" in SKILL.md)
effort: <medium (easier) | high (hard: money, sync, auth, expect/actual, concurrency)>
why: <one line naming the task property that set the tier, e.g. "touches split math in domain/">

## Goal
<One paragraph: what the user should be able to do when this is done, and why.>

## Approved design
<Mockup path (e.g. design/brainstorm/<file>.html, section X) and the decisions made in it.
Paste the key decisions; Codex cannot see this conversation.>

## Read first
- `AGENTS.md` (root)
- <nested AGENTS.md for each area touched, e.g. code/shared/src/commonMain/kotlin/app/splitevenly/ui/AGENTS.md>
- <spec or brief under docs/features/, if any>

## Files to change
- `<path>`: <what changes>
- `<path>`: <what changes>

## Out of scope
- <things Codex must not touch or "improve" while it is there>

## Acceptance checks
- [ ] <observable behavior 1>
- [ ] <observable behavior 2>
- [ ] <edge case: empty / offline / one-member group, etc.>

## Verify (run from `code/`)
- `./gradlew :shared:compileAndroidMain`
- `./gradlew :shared:compileKotlinIosSimulatorArm64`
- <tests to add or run, e.g. `./gradlew :shared:testAndroidHostTest --tests '...'`>
