<script lang="ts">
  /**
   * `/help`: every article as its question, its one-sentence answer and a link. `FAQPage` JSON-LD in
   * the body for the same reason as `HelpArticle.svelte`.
   */
  import Header from './Header.svelte';
  import Footer from './Footer.svelte';
  import LegalDoc from './LegalDoc.svelte';
  import { ARTICLES, HELP_UPDATED, faqJsonLd, helpPath, jsonLdScript } from '../lib/help.ts';
  import { SITE_ORIGIN } from '../lib/seo.ts';
</script>

<div class="site-root">
  <Header current="help" />

  <LegalDoc
    eyebrow="Help"
    title="Evenly Help Center"
    meta={`Step-by-step answers · Updated ${HELP_UPDATED}`}
    summary="Short answers to the questions people ask most, with the exact buttons to tap in the app."
    quoted={false}
  >
    <section class="site-doc-section">
      <span class="site-sn">01</span>
      <h2>Questions</h2>
      <ul class="site-help-list">
        {#each ARTICLES as a}
          <li>
            <a href={helpPath(a.slug)}>{a.question}</a>
            <p>{a.answer}</p>
          </li>
        {/each}
      </ul>
    </section>

    <section class="site-doc-section">
      <span class="site-sn">02</span>
      <h2>Still need help?</h2>
      <p>
        Visit <a href="/support">Support</a> or email
        <a href="mailto:tech.octagontechnologies@gmail.com">tech.octagontechnologies@gmail.com</a>.
      </p>
    </section>
  </LegalDoc>

  {@html jsonLdScript(faqJsonLd(SITE_ORIGIN))}

  <Footer />
</div>
