<script lang="ts">
  /**
   * "Add your name": the sheet "Not on the list" opens over "Who are you?" on the invite page
   * (mockup `design/web-join-add-name-sheet.html`, 2026-12-13). It replaced a whole page whose heading,
   * eyebrow and "You're invited" line only restated what the page behind already shows.
   *
   * Same rules as the bill flow's `NameEntry` (spec §2.4): an exact duplicate is blocked with one-tap
   * suffixes, a near match is offered as "is that you?" and never blocks. Every message shares the one
   * slot under the field. "Join group" is never `disabled` (root AGENTS.md §7): it says what is missing on tap.
   */
  import Sheet from '../../components/Sheet.svelte';
  import { money, shortDate } from '../../lib/format.ts';
  import type { Candidate } from '../../lib/api.ts';
  import type { JoinStore } from '../../lib/join.svelte.ts';

  const { store, onclose }: { store: JoinStore; onclose: () => void } = $props();

  let name = $state('');
  let input = $state<HTMLInputElement | null>(null);
  let blockedFor = $state<string | null>(null);
  let suggestions = $state<string[]>([]);
  let suggestion = $state<Candidate | null>(null);
  let hint = $state<string | null>(null);

  const trimmed = $derived(name.trim().replace(/\s+/g, ' '));
  const isBlocked = $derived(blockedFor !== null && trimmed.toLowerCase() === blockedFor.toLowerCase());
  const canSubmit = $derived(trimmed.length > 0 && !isBlocked);
  /** "I'm Mary" only when Mary is on the list behind: a blocked name can also belong to an account holder. */
  const blockedCandidate = $derived(
    isBlocked ? store.candidates.find((c) => c.name.toLowerCase() === blockedFor!.toLowerCase()) : undefined,
  );
  const showError = $derived(isBlocked || hint !== null || store.error !== null);

  // After `Sheet` focuses its panel, so the field wins and the keyboard comes up.
  $effect(() => {
    queueMicrotask(() => input?.focus());
  });

  async function submit(force = false) {
    if (!canSubmit) {
      hint = trimmed.length === 0 ? 'Type your name first.' : null;
      return;
    }
    hint = null;
    const result = await store.submitName(trimmed, force);
    if (result.kind === 'blocked') {
      blockedFor = trimmed;
      suggestions = result.suggestions;
      suggestion = null;
    } else if (result.kind === 'suggestion') {
      suggestion = result.candidate;
    }
  }

  function onInput() {
    hint = null;
    suggestion = null;
  }

  function useSuffix(value: string) {
    name = value;
    blockedFor = null;
    suggestions = [];
    input?.focus();
  }
</script>

<Sheet title="Add your name" {onclose}>
  <input
    bind:this={input}
    class="inp"
    class:inp--bad={showError}
    type="text"
    maxlength="40"
    autocomplete="name"
    enterkeyhint="go"
    placeholder="Your name"
    aria-label="Your name"
    aria-invalid={showError}
    aria-describedby="join-name-msg"
    bind:value={name}
    oninput={onInput}
    onkeydown={(e) => e.key === 'Enter' && submit()}
  />

  <div class="jn-slot" id="join-name-msg" role="alert">
    {#if isBlocked}
      <div class="jn-err">There's already a {blockedFor} in this group. Add something so people can tell you apart.</div>
      {#if suggestions.length > 0 || blockedCandidate}
        <div class="chips">
          {#each suggestions as s (s)}
            <button type="button" class="chip chip--pick" onclick={() => useSuffix(s)}>{s}</button>
          {/each}
          {#if blockedCandidate}
            <button type="button" class="chip chip--pick" onclick={() => store.claim(blockedCandidate.userId)}>
              I'm {blockedCandidate.name}
            </button>
          {/if}
        </div>
      {/if}
    {:else if hint}
      <div class="jn-err">{hint}</div>
    {:else if store.error}
      <div class="jn-err">{store.error}</div>
    {:else if suggestion}
      <div class="note note--blue jn-ask">
        There's already a <b>{suggestion.name}</b> here.
        {#if suggestion.evidence.length > 0}
          {@const e = suggestion.evidence[0]}
          They were on {e.title} on {shortDate(e.date)}{e.currency ? ` (${money(e.amountSubunits, e.currency)})` : ''}.
        {/if}
        Is that you?
        <div class="chips">
          <button type="button" class="chip chip--pick chip--picked" onclick={() => store.claim(suggestion!.userId)}>
            Yes, that's me
          </button>
          <button type="button" class="chip chip--pick" onclick={() => submit(true)}>No, I'm someone else</button>
        </div>
      </div>
    {/if}
  </div>

  <button type="button" class="btn" aria-busy={store.busy} onclick={() => submit()}>
    {store.busy ? 'Joining…' : 'Join group'}
  </button>
</Sheet>

<style>
  /* Keeps its height when empty, so the button does not jump when a message appears. */
  .jn-slot {
    min-height: 22px;
    margin: 8px 2px 14px;
    font-size: 15px;
    line-height: 1.4;
  }
  /* Darker than --red: 15px text at --red's contrast on white is too faint to read at the table. */
  .jn-err {
    color: #b4383c;
  }
  .jn-ask {
    margin: 0;
  }
  .chips {
    margin-top: 10px;
  }
</style>
