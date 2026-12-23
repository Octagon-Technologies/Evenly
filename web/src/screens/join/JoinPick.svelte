<script lang="ts">
  /**
   * "Who are you?" on the invite page: the bill flow's recognition grid (spec §2.3), for a group.
   * It is the page's first screen, so its header also says what the link is (the group and who is in it).
   *
   * Someone may already have added this friend by name. Picking that name keeps their expenses with them;
   * typing it again would make a duplicate person. Account holders are listed too (spec §4.4), so
   * Andrew can open his own group on a laptop.
   */
  import KeepName from '../../components/KeepName.svelte';
  import ErrorBanner from '../../components/ErrorBanner.svelte';
  import WhoHeader from '../../components/WhoHeader.svelte';
  import NamePicker from '../../components/NamePicker.svelte';
  import AppBlock from '../../components/AppBlock.svelte';
  import type { JoinStore } from '../../lib/join.svelte.ts';

  const { store }: { store: JoinStore } = $props();
</script>

<div class="page">
  {#if store.switching && store.me}<KeepName name={store.me} onkeep={() => store.keepName()} />{/if}
  <div class="scroll">
    {#if store.header}
      {@const h = store.header}
      <WhoHeader
        title={h.groupName}
        sub={store.whoLine ?? `${h.memberCount} ${h.memberCount === 1 ? 'person' : 'people'}`}
        emoji={h.emoji}
        hint={store.candidates.length > 0 ? 'Tap your name to join' : 'Add your name to join'}
      />
    {/if}

    {#if store.error}
      <ErrorBanner message={store.error} />
    {/if}

    <NamePicker
      candidates={store.candidates}
      withEvidence
      onpick={(userId) => store.claim(userId)}
      onnew={() => (store.phase = 'name_entry')}
    />

    <AppBlock benefit="Keep this group with all your others." openHref={`splitevenly://j/${store.token}`} />
  </div>
</div>
