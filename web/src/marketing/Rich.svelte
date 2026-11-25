<script lang="ts">
  /** One line of help-article `RichText`: `**Label**` as bold, `[text](/path)` as a link, no `{@html}`. */
  import { richParts, type RichText } from '../lib/help.ts';

  const { text }: { text: RichText } = $props();
</script>

{#each richParts(text) as part}{#if part.kind === 'bold'}<strong>{part.text}</strong>{:else if part.kind === 'link'}<a href={part.href}>{part.text}</a>{:else}{part.text}{/if}{/each}
