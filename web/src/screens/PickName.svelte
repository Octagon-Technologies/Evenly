<script lang="ts">
  /**
   * Frame 1, "Who are you?" (spec §2.3 tier 2): recognition, not a search box. A guest asked to type
   * types, and we get a duplicate person; a name she can tap is answered in a second.
   *
   * Only **unclaimed placeholders** are ever listed (§4.4). Real accounts are never selectable: if
   * they were, anyone with the link could tap "I'm Andrew" and spend Andrew's money.
   */
  import ErrorBanner from '../components/ErrorBanner.svelte';
  import WhoHeader from '../components/WhoHeader.svelte';
  import NamePicker from '../components/NamePicker.svelte';
  import AppBlock from '../components/AppBlock.svelte';
  import { money } from '../lib/format.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store }: { store: ClaimStore } = $props();

  async function pick(userId: string) {
    const { won } = await store.claimPlaceholder(userId, 'pick_name_list');
    if (won) await store.enterClaiming();
  }
</script>

<div class="page">
  <div class="scroll">
    {#if store.header}
      {@const h = store.header}
      <WhoHeader
        title={h.title}
        sub={h.kind === 'quick' ? `${h.payerName ?? 'Someone'} paid` : h.groupName}
        amount={money(h.totalSubunits, h.currency)}
        hint={h.itemCount > 0 ? 'Tap your name, then pick what you had' : 'Tap your name to see your share'}
      />
    {/if}

    {#if store.error}
      <ErrorBanner message={store.error} />
    {/if}

    <NamePicker
      candidates={store.candidates}
      withEvidence={!store.isQuickSplit}
      onpick={pick}
      onnew={() => (store.phase = 'name_entry')}
    />

    <!-- §4.4: a web guest may never act as an account holder, so the app is the way in for anyone who has it. -->
    <AppBlock
      benefit="Keep this bill with all your others."
      openHref={store.isQuickSplit ? `splitevenly://s/${store.billToken}` : undefined}
    />
  </div>
</div>
