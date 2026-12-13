import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { ARTICLES, faqJsonLd, howToJsonLd, jsonLdScript, plain, richParts } from '../src/lib/help.ts';
import { PAGES, SITE_ORIGIN } from '../src/lib/seo.ts';
import { resolveRoute } from '../src/lib/router.ts';

const at = (pathname: string) => resolveRoute({ pathname, search: '' });
const text = (a: (typeof ARTICLES)[number]) =>
  [a.question, a.short, a.answer, ...a.sections.flatMap((s) => [s.heading ?? '', ...s.steps]), ...(a.notes ?? []).flatMap((n) => [n.heading, ...n.body])].join('\n');

test('every article routes, and an unknown help slug falls through like any unknown path', () => {
  assert.deepEqual(at('/help'), { kind: 'help' });
  assert.deepEqual(at('/help/'), { kind: 'help' });
  for (const a of ARTICLES) assert.deepEqual(at(`/help/${a.slug}`), { kind: 'help-article', slug: a.slug });
  assert.deepEqual(at('/help/not-an-article'), { kind: 'waitlist' });
});

test('every article has its own indexable seo row', () => {
  for (const a of ARTICLES) {
    const row = PAGES[`help:${a.slug}`];
    assert.equal(row.canonical, `/help/${a.slug}`);
    assert.ok(row.description.length > 50 && row.description.length <= 200, `${a.slug} description length`);
  }
  assert.equal(PAGES.help.canonical, '/help');
});

test('slugs are unique and the answer is one sentence', () => {
  assert.equal(new Set(ARTICLES.map((a) => a.slug)).size, ARTICLES.length);
  for (const a of ARTICLES) {
    assert.equal(plain(a.answer).split(/[.?!](?:\s|$)/).filter((s) => s.trim()).length, 1, a.slug);
  }
});

test('no em dashes in any article (user-facing copy rule)', () => {
  for (const a of ARTICLES) assert.ok(!text(a).includes('—'), a.slug);
});

test('every internal link in an article points at a real page', () => {
  const known = new Set(['/help', '/support', ...ARTICLES.map((a) => `/help/${a.slug}`)]);
  for (const a of ARTICLES) {
    for (const part of richParts(text(a))) {
      if (part.kind === 'link') assert.ok(known.has(part.href), `${a.slug} links to ${part.href}`);
    }
  }
});

test('the sitemap lists the index and every article', () => {
  const sitemap = readFileSync(new URL('../public/sitemap.xml', import.meta.url), 'utf8');
  assert.ok(sitemap.includes(`<loc>${SITE_ORIGIN}/help</loc>`));
  for (const a of ARTICLES) assert.ok(sitemap.includes(`<loc>${SITE_ORIGIN}/help/${a.slug}</loc>`), a.slug);
});

test('JSON-LD is valid JSON of the right schema.org type, and cannot close its script tag', () => {
  for (const a of ARTICLES) {
    const ld = howToJsonLd(a, SITE_ORIGIN) as { '@type': string; step: unknown[]; name: string };
    assert.equal(ld['@type'], 'HowTo');
    assert.equal(ld.name, a.question);
    assert.ok(ld.step.length > 0);
  }
  const faq = faqJsonLd(SITE_ORIGIN) as { mainEntity: unknown[] };
  assert.equal(faq.mainEntity.length, ARTICLES.length);
  const tag = jsonLdScript({ x: '</script><b>' });
  assert.equal(tag.match(/<\/script>/g)?.length, 1);
});

// Runs only after `npm run build`: the prerendered HTML is what a crawler reads.
const dist = new URL('../dist/', import.meta.url);
test('prerendered help pages carry their text, canonical and parseable JSON-LD', { skip: !existsSync(new URL('help.html', dist)) }, () => {
  // `index.html` ships a site-wide `@graph` block in the head; the page's own block is in the body.
  // Every block must parse, and exactly one must be the page's.
  const ldOf = (html: string) => {
    const blocks = [...html.matchAll(/<script type="application\/ld\+json">([\s\S]*?)<\/script>/g)].map((m) => JSON.parse(m[1]));
    const own = blocks.filter((b) => b['@type'] === 'HowTo' || b['@type'] === 'FAQPage');
    assert.equal(own.length, 1, 'one page-level JSON-LD block');
    return own[0];
  };
  const index = readFileSync(new URL('help.html', dist), 'utf8');
  assert.ok(index.includes(`<link rel="canonical" href="${SITE_ORIGIN}/help" />`));
  assert.equal(ldOf(index)['@type'], 'FAQPage');

  for (const a of ARTICLES) {
    const html = readFileSync(new URL(`help/${a.slug}.html`, dist), 'utf8');
    assert.ok(html.includes(`<link rel="canonical" href="${SITE_ORIGIN}/help/${a.slug}" />`), a.slug);
    assert.ok(html.includes('content="index, follow'), `${a.slug} indexable`);
    const ld = ldOf(html);
    assert.equal(ld['@type'], 'HowTo');
    assert.equal(ld.name, a.question);
    // The first step's visible text is in the body, not only in the JSON-LD.
    const firstStep = plain(a.sections[0].steps[0]).replace(/'/g, '&#39;').slice(0, 30);
    const body = html.slice(html.indexOf('<div id="app">')).replace(/<[^>]+>/g, '');
    assert.ok(body.includes(firstStep) || body.includes(plain(a.sections[0].steps[0]).slice(0, 30)), `${a.slug} step text`);
  }
});

test('a payment screenshot discloses the whole group and the image link before upload', () => {
  const note = ARTICLES.find((a) => a.slug === 'add-a-payment-screenshot')!.notes![0].body.join(' ');
  assert.match(note, /everyone in (this|the) group/i);
  assert.match(note, /anyone with the image link/i);
  assert.doesNotMatch(note, /only the other person/i);
});

test('cancelling the audience warning never opens the file picker', async () => {
  const { chooseProof } = await import('../src/lib/proofAudience.ts');
  let opens = 0;
  chooseProof(() => opens++, (message) => {
    assert.match(message, /including people who join later/);
    return false;
  });
  assert.equal(opens, 0);
  chooseProof(() => opens++, () => true);
  assert.equal(opens, 1);
});
