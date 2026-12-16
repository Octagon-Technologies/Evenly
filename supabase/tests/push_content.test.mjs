// Node 22.14+. Exercise the real message builder with an isolated token table and fake FCM.
import { stripTypeScriptTypes } from 'node:module';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import assert from 'node:assert/strict';

test('a push carries the event wording and the IDs it was called with', async () => {
  const source = readFileSync(new URL('../functions/push-notify/index.ts', import.meta.url), 'utf8')
    .replace(/^import .*supabase-js.*$/m, '').split('async function getAccessToken(')[0];
  const makeHandler = new Function('Deno', 'createClient', 'fetch', 'getAccessToken', stripTypeScriptTypes(source));
  const installation = 'recipient-phone';
  const db = { from(table) {
    return {
      select() { return this; }, eq() { return this; }, in() { return this; },
      then(resolve) {
        resolve({ data: table === 'members' ? [{ user_id: 'recipient' }] : [{ id: installation }] });
      },
    };
  } };
  let handler;
  const sent = [];
  makeHandler({
    serve(fn) { handler = fn; },
    env: { get: key => key === 'FCM_SERVICE_ACCOUNT' ? '{"project_id":"fake"}' : 'fake' },
  }, () => db, async (_, init) => {
    sent.push(JSON.parse(init.body).message);
    return new Response('{}');
  }, async () => 'fake');
  const result = await handler(new Request('https://example.invalid/', {
    method: 'POST', headers: { Authorization: 'Bearer fake' },
    body: JSON.stringify({
      groupId: 'trip123', title: 'Alice paid Bob', body: 'JPY 500 in Tokyo',
      data: { groupId: 'trip123', expenseId: 'bill456' },
    }),
  }));
  assert.equal(result.status, 200);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].token, installation);
  assert.deepEqual(sent[0].notification, { title: 'Alice paid Bob', body: 'JPY 500 in Tokyo' });
  assert.deepEqual(sent[0].data, { groupId: 'trip123', expenseId: 'bill456' });
});
