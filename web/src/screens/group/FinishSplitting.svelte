<script lang="ts">
  /**
   * The app's Finish splitting chooser (`bill/BillChooserScreen.kt`) after a guest saves a By-items bill:
   * pick on this phone (the bill's claim page, the web's assign cards) or share the bill's link.
   *
   * The bill is already saved, so Back and either option leave it in place. It also stays under "Needs
   * your pick" on the group page until the guest picks.
   */
  import Screen from '../../components/Screen.svelte';
  import Icon from '../../components/Icon.svelte';

  interface Props {
    title: string;
    billToken: string;
    onclose: () => void;
    onpick: (event: MouseEvent, billToken: string) => void;
  }

  const { title, billToken, onclose, onpick }: Props = $props();

  let copied = $state<string | null>(null);
  const link = $derived(`${window.location.origin}/b/${billToken}`);

  async function share() {
    if (navigator.share) {
      try {
        await navigator.share({ title, text: `Pick what you had from ${title} on Evenly.`, url: link });
      } catch {
        // Cancelled from the share sheet: nothing to say.
      }
      return;
    }
    try {
      await navigator.clipboard.writeText(link);
      copied = 'Link copied. Paste it into a text or chat.';
    } catch {
      copied = `Copy this link: ${link}`;
    }
  }
</script>

<Screen title="Finish splitting" nav="back" onback={onclose}>
  <div class="fs">
    <div class="saved">
      <b>{title} is saved</b>
      <span>People can pick their items now or later.</span>
    </div>
    <h2 class="fs-q">How should everyone pick their items?</h2>
    <div class="evcard opt">
      <span class="ico"><Icon name="phone" size={22} /></span>
      <h3>Assign on this phone</h3>
      <p>Pick yours, or choose for anyone. Others can pick later.</p>
      <a class="btn" href={`/b/${billToken}?from=group`} onclick={(e) => onpick(e, billToken)}>Assign on this phone</a>
    </div>
    <div class="evcard opt">
      <span class="ico"><Icon name="share" size={22} /></span>
      <h3>Let friends pick on their phones</h3>
      <p>Friends can choose what they had in their browser.</p>
      <button type="button" class="btn btn--tonal" onclick={share}><Icon name="share" size={18} />Share the link</button>
      {#if copied}<div class="note note--green" role="status">{copied}</div>{/if}
    </div>
  </div>
</Screen>

<style>
  .fs {
    display: flex;
    flex-direction: column;
    gap: 14px;
  }
  .saved {
    padding: 12px 14px;
    border-radius: 14px;
    background: var(--green-tint);
    color: var(--green);
  }
  .saved b {
    display: block;
    font-size: 18px;
  }
  .saved span {
    font-size: 16px;
  }
  .fs-q {
    margin: 4px 0 0;
    font-size: 20px;
    font-weight: 700;
  }
  .opt {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 16px;
  }
  .opt h3 {
    margin: 0;
    font-size: 20px;
  }
  .opt p {
    margin: 0;
    color: var(--ink-2);
    font-size: 17px;
    line-height: 1.45;
  }
  .opt .btn {
    text-decoration: none;
  }
  .ico {
    width: 44px;
    height: 44px;
    border-radius: 12px;
    background: var(--blue-tint);
    color: var(--blue);
    display: grid;
    place-items: center;
  }
</style>
