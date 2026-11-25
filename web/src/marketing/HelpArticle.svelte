<script lang="ts">
  /**
   * One help article at `/help/<slug>`: the question as the title, the one-sentence answer as the
   * summary, then numbered steps and short notes. Content lives in `lib/help.ts`.
   *
   * The JSON-LD sits in the body, not `<svelte:head>`: `main.ts` empties `#app` before mounting, so a
   * body script is replaced by the client's identical copy, while a head one would be added twice.
   */
  import Header from './Header.svelte';
  import Footer from './Footer.svelte';
  import LegalDoc from './LegalDoc.svelte';
  import Rich from './Rich.svelte';
  import { HELP_UPDATED, howToJsonLd, jsonLdScript, type HelpArticle } from '../lib/help.ts';
  import { SITE_ORIGIN } from '../lib/seo.ts';

  const { article }: { article: HelpArticle } = $props();
  const single = $derived(article.sections.length === 1);
  const pad = (n: number) => String(n).padStart(2, '0');
</script>

<div class="site-root">
  <Header current="help" />

  <LegalDoc
    eyebrow="Help"
    title={article.question}
    meta={`Evenly Help Center · Updated ${HELP_UPDATED}`}
    summary={article.answer}
    quoted={false}
  >
    {#each article.sections as section, si}
      <section class="site-doc-section">
        <span class="site-sn">{pad(si + 1)}</span>
        <h2>{section.heading ?? 'Steps'}</h2>
        <ol>
          {#each section.steps as step, i}
            <li id={single ? `step-${i + 1}` : `s${si + 1}-step-${i + 1}`}><Rich text={step} /></li>
          {/each}
        </ol>
      </section>
    {/each}

    {#each article.notes ?? [] as note, ni}
      <section class="site-doc-section">
        <span class="site-sn">{pad(article.sections.length + ni + 1)}</span>
        <h2>{note.heading}</h2>
        {#each note.body as para}
          <p><Rich text={para} /></p>
        {/each}
      </section>
    {/each}

    <section class="site-doc-section">
      <span class="site-sn">{pad(article.sections.length + (article.notes?.length ?? 0) + 1)}</span>
      <h2>Still stuck?</h2>
      <p>
        See <a href="/help">all help articles</a>, or email
        <a href="mailto:tech.octagontechnologies@gmail.com">tech.octagontechnologies@gmail.com</a> and tell us
        what you were trying to do.
      </p>
    </section>
  </LegalDoc>

  {@html jsonLdScript(howToJsonLd(article, SITE_ORIGIN))}

  <Footer />
</div>
