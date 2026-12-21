<script lang="ts">
  /**
   * Who is on a claim-list line, on one line: up to 3 overlapping faces, the names as plain text, and a
   * "+N more" chip for whoever does not fit (owner, 2026-12-13, `design/web-claim-item-people-compact.html` B4).
   *
   * Deliberately not chips per person: the open card's "Who shared this?" chips are the editable ones, and
   * read-only names in the same shape got tapped. The line never wraps, so a dish 15 people shared is as
   * tall as one eaten by one; how many names fit is measured at the real width.
   */
  import { tick } from 'svelte';
  import Avatar from './Avatar.svelte';

  interface Person {
    userId: string;
    name: string;
    isMe: boolean;
  }
  const { people }: { people: Person[] } = $props();

  let box = $state<HTMLElement>();
  let shown = $state(Infinity);
  // "+5" instead of "+5 more" when the long chip would leave no room for even one whole name.
  let short = $state(false);
  let lastWidth = -1;

  const label = (p: Person) => (p.isMe ? 'You' : p.name);

  /** Shows every name, measures them, then keeps as many as fit beside the faces and the chip. */
  async function fit() {
    if (!box) return;
    shown = Infinity;
    short = false;
    await tick();
    // Closed in between: Back can take the page away at any moment.
    if (!box) return;
    const names = [...box.querySelectorAll<HTMLElement>('.pl-n')];
    const faces = box.querySelector<HTMLElement>('.pl-faces');
    const probe = box.querySelector<HTMLElement>('.pl-probe');
    const probeShort = box.querySelector<HTMLElement>('.pl-probe--short');
    const gap = 6;
    const room = box.clientWidth - (faces ? faces.offsetWidth + gap : 0);
    const widths = names.map((n) => n.offsetWidth);
    const total = widths.reduce((a, b) => a + b, 0);
    if (total <= room) return;
    const count = (chip: number) => {
      let used = 0;
      let k = 0;
      while (k < widths.length && used + widths[k] + chip <= room) used += widths[k++];
      return k;
    };
    let k = count((probe?.offsetWidth ?? 80) + gap);
    if (k === 0) {
      short = true;
      k = count((probeShort?.offsetWidth ?? 40) + gap);
    }
    shown = Math.max(1, k);
  }

  $effect(() => {
    void people.map(label).join('|');
    fit();
  });

  $effect(() => {
    if (!box) return;
    const ro = new ResizeObserver(() => {
      const w = box!.clientWidth;
      if (w !== lastWidth) {
        lastWidth = w;
        fit();
      }
    });
    ro.observe(box);
    return () => ro.disconnect();
  });
</script>

<span class="pl" bind:this={box}>
  <span class="pl-faces" aria-hidden="true">
    {#each people.slice(0, 3) as p (p.userId)}
      <Avatar name={p.name} me={p.isMe} />
    {/each}
  </span>
  <span class="pl-names">
    {#each people.slice(0, shown) as p, i (p.userId)}
      <span class="pl-n" class:pl-n--me={p.isMe}>{#if i > 0}<span class="pl-cm">,&nbsp;</span>{/if}{label(p)}</span>
    {/each}
  </span>
  {#if shown < people.length}
    <span class="pl-more">+{people.length - shown}{short ? '' : ' more'}</span>
  {/if}
  <span class="pl-more pl-probe" aria-hidden="true">+{people.length} more</span>
  <span class="pl-more pl-probe pl-probe--short" aria-hidden="true">+{people.length}</span>
</span>

<style>
  .pl {
    position: relative;
    display: flex;
    align-items: center;
    gap: 6px;
    margin-top: 6px;
    min-width: 0;
    white-space: nowrap;
    overflow: hidden;
  }
  .pl-faces {
    display: flex;
    flex: none;
  }
  /* Bigger than the app's xs avatar, overlapped, each ringed in the card's own colour. */
  .pl-faces :global(.av) {
    width: 26px;
    height: 26px;
    font-size: 11px;
    border: 2px solid var(--ring, var(--page));
    box-shadow: 0 0 0 1px var(--border-strong);
    margin-left: -7px;
  }
  .pl-faces :global(.av:first-child) {
    margin-left: 0;
  }
  .pl-faces :global(.av--me) {
    box-shadow: none;
  }
  /* Shrinks only when even one name does not fit beside the chip; then it ends in "…". */
  .pl-names {
    flex: 0 1 auto;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    font-size: 15px;
    font-weight: 600;
    color: var(--ink);
  }
  .pl-n--me {
    color: var(--blue);
  }
  .pl-cm {
    color: var(--ink-2);
    font-weight: 400;
  }
  /* Card-coloured, quiet outline: unlike the 44px picker chips, it never looks like a control. */
  .pl-more {
    flex: none;
    display: inline-flex;
    align-items: center;
    height: 26px;
    padding: 0 9px;
    border: 1px solid rgba(11, 18, 32, 0.13);
    border-radius: var(--r-pill);
    font-size: 14px;
    font-weight: 500;
    color: var(--ink-2);
  }
  .pl-probe {
    position: absolute;
    left: 0;
    top: 0;
    visibility: hidden;
    pointer-events: none;
  }
</style>
