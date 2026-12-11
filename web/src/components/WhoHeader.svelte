<script lang="ts">
  /**
   * The top of "Who are you?": the Evenly wordmark, the question, then one chip naming what the link is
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
    hint: string;
  }

  const { title, sub, emoji, amount, hint }: Props = $props();
</script>

<div class="wh-mark"><span class="wh-ic"><Feather size={15} /></span>Evenly</div>
<div class="wh-head">
  <h1 class="wh-q">Who are you?</h1>
  <div class="wh-chip">
    <span class="wh-em" aria-hidden="true">{#if emoji}{emoji}{:else}<Icon name="receipt" size={20} />{/if}</span>
    <div class="wh-txt">
      <div class="wh-t">{title}</div>
      <div class="wh-s">{sub}</div>
    </div>
    {#if amount}<span class="wh-amt mono">{amount}</span>{/if}
  </div>
</div>
<p class="wh-hint">{hint}</p>

<style>
  .wh-mark {
    display: flex;
    align-items: center;
    gap: 7px;
    font-size: 15px;
    font-weight: 700;
    letter-spacing: -0.01em;
  }
  .wh-ic {
    width: 24px;
    height: 24px;
    border-radius: 7px;
    background: #3762e3;
    color: #fff;
    display: grid;
    place-items: center;
  }
  .wh-head {
    margin-top: 22px;
    text-align: center;
  }
  .wh-q {
    font-size: 30px;
    font-weight: 700;
    letter-spacing: -0.02em;
    line-height: 1.15;
  }
  .wh-chip {
    margin-top: 14px;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 14px 10px 10px;
    border: 1px solid var(--border);
    border-radius: 16px;
    background: var(--surface);
    text-align: left;
  }
  .wh-em {
    flex: none;
    width: 40px;
    height: 40px;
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
    font-size: 15px;
    font-weight: 600;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .wh-s {
    font-size: 13px;
    color: var(--ink-2);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .wh-amt {
    flex: none;
    font-size: 16px;
    font-weight: 600;
  }
  .wh-hint {
    margin-top: 22px;
    text-align: center;
    font-size: 14px;
    color: var(--ink-2);
  }
</style>
