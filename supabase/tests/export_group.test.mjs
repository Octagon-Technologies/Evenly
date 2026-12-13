// node --test supabase/tests/export_group.test.mjs (Node 22.14+). No network or service credentials.
import { stripTypeScriptTypes } from 'node:module';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import assert from 'node:assert/strict';

const source = readFileSync(new URL('../functions/export_group/index.ts', import.meta.url), 'utf8')
  .replace(/^import .*supabase-js.*$/m, '');
const makeHandler = new Function('Deno', 'createClient', stripTypeScriptTypes(source));
async function run(result) {
  let handler;
  const db = {
    auth: { getUser: async () => ({ data: { user: { id: 'a' } } }) },
    from(table) {
      const q = {
        select() { return this; }, eq() { return this; }, is() { return this; }, in() { return this; },
        order() { return this; },
        maybeSingle() { return { data: { id: 'member' } }; },
        then(resolve) {
          resolve(table === 'settlements' ? { error: { message: 'timed out' } }
            : { data: table === 'members' ? [{ user_id: 'a' }] : [] });
        },
      };
      return q;
    },
    rpc(name, params) {
      assert.equal(name, 'export_group_snapshot');
      assert.deepEqual(params, { p_group_id: 'g', p_user_id: 'a' });
      return result;
    },
  };
  makeHandler({ serve(fn) { handler = fn; }, env: { get: () => '' } }, () => db);
  return handler(new Request('https://test.invalid/', { method: 'POST', body: JSON.stringify({ groupId: 'g' }) }));
}

test('a failed secondary payment read cannot produce a successful CSV', async () => {
  const response = await run({ error: { message: 'timed out' } });
  assert.equal(response.status, 503);
  assert.ok(!response.headers.has('Content-Disposition'));
});
test('include the last share beyond the REST limit, plus voided history', async () => {
  const response = await run({ data: {
    group: { name: 'G' }, members: [{ user_id: 'a', display_name: 'Amy' }, { user_id: 'b', display_name: 'Ben' }],
    expenses: Array.from({ length: 1001 }, (_, id) => ({ id, amount_subunits: 100, currency: 'USD',
      title: 'Dinner', expense_date: '2026-12-13', payer_user_id: 'a' })),
    shares: Array.from({ length: 1001 }, (_, expense_id) => ({ expense_id, user_id: 'b', share_owed_subunits: 100 })),
    settlements: [{ from_user_id: 'b', to_user_id: 'a', payment_amount_subunits: 100, payment_currency: 'USD', deleted_at: 5 }],
  } });
  assert.equal(response.status, 200);
  const csv = await response.text();
  assert.equal(csv.match(/Dinner/g)?.length, 1001);
  assert.match(csv, /Payment \(voided\)/);
  assert.match(csv, /1001\.00,-1001\.00/);
});
