<script lang="ts">
  /**
   * The bill as one card: receipt icon, name, who paid, then either the claim progress (claim list) or the
   * total (welcome back). Same card on every screen so a guest recognises the bill (design/web-claim-header-c-variants.html, C3).
   *
   * The claim list passes `progress` and no total: a grand total with tax and tip above a bar that measures
   * claimed food reads as two answers to "how big is this bill?" (see BillHeader.svelte).
   */
  import Icon from './Icon.svelte';
  import type { BillHeader } from '../lib/api.ts';
  import { money } from '../lib/format.ts';

  interface Props {
    header: BillHeader;
    progress?: { claimedSubunits: number; totalSubunits: number; peopleClaimed: number; peopleTotal: number };
    showTotal?: boolean;
    /** The claim page's way into Edit expense (title, date, category, who paid, tax, tip). */
    onedit?: () => void;
  }

  const { header, progress, showTotal = false, onedit }: Props = $props();

  const who = $derived(header.kind === 'quick' ? `${header.payerName ?? 'Someone'} paid` : header.groupName);
  const pct = $derived(
    progress && progress.totalSubunits > 0
      ? Math.min(100, Math.round((progress.claimedSubunits / progress.totalSubunits) * 100))
      : 0,
  );
</script>

<div class="bc">
  <div class="bc-row">
    <span class="bc-ic" aria-hidden="true"><Icon name="receipt" size={22} /></span>
    <div class="bc-txt">
      <div class="bc-t">{header.title}</div>
      <div class="bc-s">{who}</div>
    </div>
    {#if onedit}
      <button type="button" class="bc-edit" onclick={onedit}><Icon name="edit" size={16} />Edit</button>
    {/if}
  </div>
  {#if showTotal}
    <div class="bc-sep bc-total">
      <span class="bc-k">Total</span>
      <span class="bc-amt mono">{money(header.totalSubunits, header.currency)}</span>
    </div>
  {/if}
  {#if progress}
    <!-- Two numbers at one size, each with its label: a big "claimed" beside a small "of total" read as
         two unrelated figures (owner, 2026-12-18). -->
    <div class="bc-sep">
      <div class="bc-nums">
        <div class="bc-col">
          <span class="bc-k">Claimed</span>
          <b class="bc-n mono">{money(progress.claimedSubunits, header.currency)}</b>
        </div>
        <div class="bc-col bc-col--end">
          <span class="bc-k">Items total</span>
          <b class="bc-n bc-n--muted mono">{money(progress.totalSubunits, header.currency)}</b>
        </div>
      </div>
      <div
        class="bc-trk"
        role="progressbar"
        aria-valuenow={pct}
        aria-valuemin="0"
        aria-valuemax="100"
        aria-label="How much of the bill is claimed"
      >
        <i style="width:{pct}%"></i>
      </div>
      <div class="bc-ppl">{progress.peopleClaimed} of {progress.peopleTotal} people claimed</div>
    </div>
  {/if}
</div>

<style>
  .bc-edit {
    flex: none;
    margin-left: auto;
    display: inline-flex;
    align-items: center;
    gap: 6px;
    min-height: 44px;
    padding: 0 14px;
    border: 1px solid var(--border);
    border-radius: 22px;
    background: var(--surface);
    color: var(--blue);
    font: inherit;
    font-size: 15px;
    font-weight: 600;
    cursor: pointer;
  }
  .bc {
    margin-top: 14px;
    padding: 12px;
    border: 1px solid var(--border);
    border-radius: 16px;
    background: var(--surface);
  }
  .bc-row {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .bc-ic {
    flex: none;
    width: 44px;
    height: 44px;
    border-radius: 12px;
    border: 1px solid var(--border);
    background: var(--page);
    color: var(--ink-2);
    display: grid;
    place-items: center;
  }
  .bc-txt {
    flex: 1;
    min-width: 0;
  }
  .bc-t {
    font-size: 17px;
    font-weight: 600;
    color: var(--ink);
    overflow-wrap: anywhere;
  }
  .bc-s {
    font-size: 15px;
    color: var(--ink-2);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .bc-sep {
    border-top: 1px solid var(--border);
    margin-top: 12px;
    padding-top: 12px;
  }
  .bc-total {
    display: flex;
    align-items: baseline;
    justify-content: space-between;
  }
  .bc-k {
    font-size: 15px;
    color: var(--ink-2);
  }
  .bc-amt {
    font-size: 30px;
    font-weight: 600;
    color: var(--ink);
  }
  .bc-nums {
    display: flex;
    justify-content: space-between;
    align-items: flex-end;
    gap: 12px;
  }
  .bc-col {
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
  }
  .bc-col--end {
    align-items: flex-end;
    text-align: right;
  }
  .bc-n {
    font-size: 19px;
    font-weight: 600;
    color: var(--ink);
    white-space: nowrap;
  }
  .bc-n--muted {
    color: var(--ink-2);
  }
  .bc-ppl {
    margin-top: 10px;
    font-size: 15px;
    font-weight: 600;
    color: var(--ink);
  }
  .bc-trk {
    height: 8px;
    margin-top: 10px;
    background: var(--blue-tint-2);
    border-radius: 4px;
    overflow: hidden;
  }
  .bc-trk i {
    display: block;
    height: 100%;
    background: var(--blue);
    border-radius: 4px;
    transition: width 0.25s ease;
  }
</style>
