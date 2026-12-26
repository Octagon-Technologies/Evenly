<script lang="ts">
  /** `PaymentsInTheWaySheet` in the app: the payments that go when a bill's payer changes, and what goes with them. */
  import Sheet from './Sheet.svelte';
  import Avatar from './Avatar.svelte';
  import { money, paymentMethodName, shortDate } from '../lib/format.ts';
  import { alsoPaidFor, payerChangeBody, payerChangeTitle, removeLabel, type NameOf } from '../lib/payerChange.ts';
  import type { BlockingPayment } from '../lib/api.ts';

  interface Props {
    payments: BlockingPayment[];
    newPayer: string;
    me: string | null;
    /** The person's own name, never "You". */
    nameOf: NameOf;
    onconfirm: () => void;
    onclose: () => void;
  }

  const { payments, newPayer, me, nameOf, onconfirm, onclose }: Props = $props();
</script>

<Sheet title={payerChangeTitle(newPayer, me, nameOf)} {onclose}>
  <p class="sheet-sub">{payerChangeBody(payments, newPayer, me, nameOf)}</p>
  <div class="card list">
    {#each payments as p (p.ids[0])}
      {@const also = alsoPaidFor(p.alsoFor)}
      <div class="row">
        <Avatar name={nameOf(p.fromUserId)} me={p.fromUserId === me} size="md" />
        <div class="grow">
          <b>{p.fromUserId === me ? 'You' : nameOf(p.fromUserId)} paid {p.toUserId === me ? 'you' : nameOf(p.toUserId)}</b>
          <div class="sub">{[shortDate(new Date(p.settledAt).toISOString()), paymentMethodName(p.app)].filter(Boolean).join(' · ')}</div>
          {#if also}<div class="sub">{also}</div>{/if}
        </div>
        <span class="mono amt">{money(p.amountSubunits, p.currency)}</span>
      </div>
    {/each}
  </div>
  <button type="button" class="btn btn--danger" onclick={onconfirm}>{removeLabel(payments.length)}</button>
  <button type="button" class="btn btn--text" onclick={onclose}>Cancel</button>
</Sheet>

<style>
  .list { max-height: 45vh; overflow-y: auto; }
  .row { align-items: center; }
  .row:last-child { border-bottom: 0; }
  .grow { flex: 1; min-width: 0; }
  .sub { color: var(--ink-2); font-size: 14px; line-height: 1.4; margin-top: 2px; }
  .amt { font-weight: 600; }
</style>
