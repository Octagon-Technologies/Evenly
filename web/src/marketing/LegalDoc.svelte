<script lang="ts">
  /** Shared shell for Privacy, Terms, Support and the help pages: eyebrow, serif title, meta line, italic pull-quote summary,
      then whatever numbered sections the page passes in. */
  import type { Snippet } from 'svelte';

  const {
    eyebrow = 'Legal',
    title,
    meta,
    summary,
    quoted = true,
    children,
  }: { eyebrow?: string; title: string; meta: string; summary: string; quoted?: boolean; children: Snippet } = $props();
</script>

<div class="site-doc">
  <div class="site-doc-eyebrow">{eyebrow}</div>
  <h1>{title}</h1>
  <div class="site-doc-meta">{meta}</div>
  <p class="site-doc-summary">{quoted ? `"${summary}"` : summary}</p>
  {@render children()}
</div>
