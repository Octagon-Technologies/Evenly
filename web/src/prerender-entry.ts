/**
 * The build-time half of the site: the same marketing components, compiled for the server so
 * `prerender.mjs` can write real HTML into `dist/`.
 *
 * It exists because this bundle is a static SPA and the landing page is now the thing the whole
 * business depends on being found. Shipping `<div id="app"></div>` and hoping the crawler runs the
 * bundle costs a rendering round trip at best, and everything at worst.
 *
 * Only the marketing routes are here. The claim flow needs a live bill and is `noindex` anyway, so
 * prerendering it would be work in service of a page no crawler may keep.
 */
import { render } from 'svelte/server';
import type { Component } from 'svelte';
import Waitlist from './marketing/Waitlist.svelte';
import Home from './marketing/Home.svelte';
import Privacy from './marketing/Privacy.svelte';
import Terms from './marketing/Terms.svelte';
import DeleteAccount from './marketing/DeleteAccount.svelte';
import Support from './marketing/Support.svelte';
import HelpIndex from './marketing/HelpIndex.svelte';
import HelpArticle from './marketing/HelpArticle.svelte';
import { ARTICLES, articleBySlug, helpPath, llmsTxt } from './lib/help.ts';
import { PAGES, SITE_ORIGIN, type PageKind } from './lib/seo.ts';

const COMPONENTS = {
  waitlist: Waitlist,
  home: Home,
  privacy: Privacy,
  terms: Terms,
  'delete-account': DeleteAccount,
  support: Support,
  help: HelpIndex,
} as const;

type Kind = keyof typeof COMPONENTS | `help:${string}`;

/** Path each prerendered page is served at. `/` and `/waitlist` are the same page, twice. */
export const PRERENDERED: { kind: Kind; path: string; file: string }[] = [
  { kind: 'waitlist', path: '/', file: 'index.html' },
  { kind: 'waitlist', path: '/waitlist', file: 'waitlist.html' },
  { kind: 'home', path: '/home', file: 'home.html' },
  { kind: 'privacy', path: '/privacy', file: 'privacy.html' },
  { kind: 'terms', path: '/terms', file: 'terms.html' },
  { kind: 'delete-account', path: '/delete-account', file: 'delete-account.html' },
  { kind: 'support', path: '/support', file: 'support.html' },
  { kind: 'help', path: '/help', file: 'help.html' },
  // `cleanUrls` serves `help/<slug>.html` at `/help/<slug>`, before the catch-all rewrite to `/`.
  ...ARTICLES.map((a) => ({ kind: `help:${a.slug}` as const, path: helpPath(a.slug), file: `help/${a.slug}.html` })),
];

export function renderPage(kind: Kind): { body: string; head: string } {
  // `StoreBadges` still uses the legacy `export let` API, which widens the union enough that
  // `render`'s overloads stop resolving. Every component here takes no props, so the cast is the
  // narrowing rather than a claim about a shape.
  if (kind.startsWith('help:')) {
    const article = articleBySlug(kind.slice('help:'.length));
    if (!article) throw new Error(`prerender: no help article for ${kind}`);
    return render(HelpArticle, { props: { article } });
  }
  const { body, head } = render(COMPONENTS[kind as keyof typeof COMPONENTS] as unknown as Component<Record<string, never>>);
  return { body, head };
}

export { PAGES, SITE_ORIGIN, llmsTxt };
export type { PageKind };
