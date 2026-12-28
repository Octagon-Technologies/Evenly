import assert from 'node:assert/strict';
import { test } from 'node:test';
import { cleanDeep, cleanRecording, hideLinkSecrets } from '../src/lib/analyticsPrivacy.ts';

test('hides the secret part of every private link', () => {
  for (const kind of ['b', 'j', 's', 'g']) {
    assert.equal(hideLinkSecrets(`https://split-evenly.app/${kind}/AbC123-x?q=1`), `https://split-evenly.app/${kind}/hidden?q=1`);
    assert.equal(hideLinkSecrets(`splitevenly://${kind}/AbC123`), `splitevenly://${kind}/hidden`);
  }
  assert.equal(hideLinkSecrets('https://split-evenly.app/?b=AbC123AbC123AbC1&x=2'), 'https://split-evenly.app/?b=hidden&x=2');
});

test('leaves public pages alone', () => {
  const url = 'https://split-evenly.app/help/split-a-bill?utm=1';
  assert.equal(hideLinkSecrets(url), url);
});

test('cleans nested event properties', () => {
  assert.deepEqual(cleanDeep({ event: 'x', properties: { $current_url: 'https://e.app/b/tok', list: ['/j/tok'], n: 1 } }), {
    event: 'x', properties: { $current_url: 'https://e.app/b/hidden', list: ['/j/hidden'], n: 1 },
  });
});

test('recordings lose worded attributes, in full pages and in later changes', () => {
  const node = { tagName: 'button', attributes: { class: 'x', 'aria-label': 'Viewing as Andrew', href: '/b/tok' } };
  const change = { attributes: [{ id: 1, attributes: { 'aria-label': 'Chicken, Mary', class: 'y' } }] };
  assert.deepEqual(cleanRecording([node, change]), [
    { tagName: 'button', attributes: { class: 'x', href: '/b/hidden' } },
    { attributes: [{ id: 1, attributes: { class: 'y' } }] },
  ]);
});
