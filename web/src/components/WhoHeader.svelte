<script lang="ts">
  /**
   * The top of "Who are you?": the feather in a rounded square beside the question (no wordmark, 2026-12-12), then one chip naming what the link is
   * for (the bill, or the group). The chip still proves the page is real before it asks for a name
   * (spec §3.1), in one line instead of a paragraph.
   */
  import Feather from './Feather.svelte';
  import Icon from './Icon.svelte';

  interface Props {
    title: string;
    sub: string;
    /** An emoji (a group's), else a receipt icon. */
    emoji?: string;
    amount?: string;
    /** What the link is for, in a sentence, for a guest who has never heard of Evenly (the group invite). */
    note?: string;
    hint: string;
  }

  const { title, sub, emoji, amount, note, hint }: Props = $props();
</script>

<div class="wh-head">
  <div class="wh-qrow">
    <span class="wh-ic"><Feather size={26} /></span>
    <h1 class="wh-q">Who are you?</h1>
  </div>
  <div class="wh-chip">
    <span class="wh-em" aria-hidden="true">{#if emoji}{emoji}{:else}<Icon name="receipt" size={20} />{/if}</span>
    <div class="wh-txt">
      <div class="wh-t">{title}</div>
      <div class="wh-s">{sub}</div>
    </div>
    {#if amount}<span class="wh-amt mono">{amount}</span>{/if}
  </div>
</div>
{#if note}<p class="wh-note">{note}</p>{/if}
<p class="wh-hint" class:wh-hint--after-note={!!note}>{hint}</p>

<style>
  .wh-qrow {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .wh-ic {
    flex: none;
    width: 44px;
    height: 44px;
    border-radius: 12px;
    background: #3762e3;
    color: #fff;
    display: grid;
    place-items: center;
  }
  .wh-head {
    margin-top: 8px;
  }
  .wh-q {
    font-size: 32px;
    font-weight: 700;
    letter-spacing: -0.02em;
    line-height: 1.1;
  }
  .wh-chip {
    margin-top: 20px;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px 14px 12px 12px;
    border: 1px solid var(--border);
    border-radius: 16px;
    background: var(--surface);
    text-align: left;
  }
  .wh-em {
    flex: none;
    width: 44px;
    height: 44px;
    border-radius: 12px;
    border: 1px solid var(--border);
    background: var(--page);
    color: var(--ink-2);
    display: grid;
    place-items: center;
    font-size: 20px;
  }
  .wh-txt {
    flex: 1;
    min-width: 0;
  }
  .wh-t {
    font-size: 17px;
    font-weight: 600;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .wh-s {
    font-size: 15px;
    color: var(--ink-2);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .wh-amt {
    flex: none;
    font-size: 18px;
    font-weight: 600;
  }
  .wh-note {
    margin-top: 14px;
    font-size: 16px;
    line-height: 1.45;
    color: var(--ink-2);
  }
  .wh-hint {
    margin-top: 22px;
    font-size: 16px;
    color: var(--ink-2);
  }
  .wh-hint--after-note {
    margin-top: 18px;
    font-weight: 600;
    color: var(--ink);
  }
</style>
