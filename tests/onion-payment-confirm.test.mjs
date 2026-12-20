import test from 'node:test';
import assert from 'node:assert/strict';
import { confirmOnionPayment, nextExpiry, PLAN_DURATION_MS } from '../api/onion-payment-confirm.js';
import { onionStore } from '../api/onion-store.js';

const SECRET = 'shared-secret-0123456789abcdef';
const NOW = Date.UTC(2027, 0, 1);
const REF = 'onion_abc12345';

function fakeStore(orders = {}, users = {}) {
  const applied = new Set();
  return {
    orders, users, applied,
    async findOrder(ref) { return orders[ref] ?? null; },
    async applyPayment({ reference, login, durationMs, now }) {
      if (applied.has(reference)) return { applied: false, expiresAt: users[login]?.expiresAt ?? 0 };
      applied.add(reference);
      const expiresAt = nextExpiry(users[login]?.expiresAt ?? 0, now, durationMs);
      users[login] = { expiresAt };
      return { applied: true, expiresAt };
    },
  };
}
const order = (over = {}) => ({ reference: REF, login: 'alice', plan: 'monthly', currency: 'USD', amount: 3, providerChargeId: 'chg_1', status: 'pending', ...over });
const settle = (over = {}) => ({ source: 'wybuild-flutterwave-v4', action: 'settle', id: 'chg_1', reference: REF, status: 'succeeded', amount: 3, currency: 'USD', customerEmail: 'a@b.c', ...over });
const run = (body, store, secretHeader = SECRET) => confirmOnionPayment({ secretHeader, expectedSecret: SECRET, body, store, now: NOW });
const runWithoutSecret = (body, store) => confirmOnionPayment({ secretHeader: null, expectedSecret: SECRET, body, store, now: NOW });

test('fails closed when the shared secret is not configured', async () => {
  const r = await confirmOnionPayment({ secretHeader: '', expectedSecret: '', body: settle(), store: fakeStore({ [REF]: order() }), now: NOW });
  assert.equal(r.status, 500);
});

test('rejects a wrong or missing secret before reading anything', async () => {
  const s = fakeStore({ [REF]: order() });
  assert.equal((await run(settle(), s, 'wrong')).status, 401);
  assert.equal((await runWithoutSecret(settle(), s)).status, 401);
  assert.equal(s.applied.size, 0);
});

test('lookup returns the stored Flutterwave charge id, or 404 until it exists', async () => {
  const s = fakeStore({ [REF]: order() });
  assert.deepEqual((await run({ source: 'wybuild-flutterwave-v4', action: 'lookup', reference: REF }, s)).body, { providerChargeId: 'chg_1' });
  const none = fakeStore({ [REF]: order({ providerChargeId: undefined }) });
  assert.equal((await run({ source: 'wybuild-flutterwave-v4', action: 'lookup', reference: REF }, none)).status, 404);
});

test('a succeeded settlement at the plan price grants the plan duration from now', async () => {
  const s = fakeStore({ [REF]: order() });
  const r = await run(settle(), s);
  assert.equal(r.status, 200);
  assert.equal(r.body.applied, true);
  assert.equal(r.body.expiresAt, NOW + PLAN_DURATION_MS.monthly);
  assert.equal(s.users.alice.expiresAt, NOW + PLAN_DURATION_MS.monthly);
});

test('the same settlement delivered twice grants time only once', async () => {
  const s = fakeStore({ [REF]: order() });
  await run(settle(), s);
  const again = await run(settle(), s);
  assert.equal(again.body.applied, false);
  assert.equal(s.users.alice.expiresAt, NOW + PLAN_DURATION_MS.monthly);
});

test('a second purchase stacks onto unexpired time and never shortens it', async () => {
  const s = fakeStore({ [REF]: order() }, { alice: { expiresAt: NOW + 5 * 24 * 3600e3 } });
  await run(settle(), s);
  assert.equal(s.users.alice.expiresAt, NOW + 5 * 24 * 3600e3 + PLAN_DURATION_MS.monthly);
  assert.equal(nextExpiry(NOW - 1000, NOW, PLAN_DURATION_MS.daily), NOW + PLAN_DURATION_MS.daily, 'expired time restarts from now');
});

test('rejects an amount that does not match the plan price, without granting', async () => {
  const s = fakeStore({ [REF]: order() });
  assert.equal((await run(settle({ amount: 0.5 }), s)).status, 422);
  assert.equal(s.applied.size, 0);
});

test('rejects non-USD settlements', async () => {
  const s = fakeStore({ [REF]: order() });
  assert.equal((await run(settle({ currency: 'NGN', amount: 4500 }), s)).status, 422);
  assert.equal(s.applied.size, 0);
});

test('a failed or cancelled charge is acknowledged but grants nothing', async () => {
  const s = fakeStore({ [REF]: order() });
  const r = await run(settle({ status: 'failed' }), s);
  assert.deepEqual(r.body, { applied: false, reason: 'not_paid' });
  assert.equal(s.applied.size, 0);
});

test('a charge that is still pending, or an unknown order, answers 404 so WyBuild retries', async () => {
  assert.equal((await run(settle({ status: 'pending' }), fakeStore({ [REF]: order() }))).status, 404);
  assert.equal((await run(settle(), fakeStore({}))).status, 404);
});

test('a settlement for a different charge than the order recorded is refused', async () => {
  const s = fakeStore({ [REF]: order() });
  assert.equal((await run(settle({ id: 'chg_other' }), s)).status, 409);
  assert.equal(s.applied.size, 0);
});

test('rejects malformed references and bodies', async () => {
  const s = fakeStore({});
  assert.equal((await run(settle({ reference: 'wb-1' }), s)).status, 400);
  assert.equal((await run(settle({ source: 'someone-else' }), s)).status, 400);
  assert.equal((await run(null, s)).status, 400);
});

test('with no store connected, nothing is granted and the call throws for a retry', async () => {
  await assert.rejects(onionStore.findOrder(REF), (e) => e.code === 'STORE_NOT_CONNECTED');
  await assert.rejects(onionStore.applyPayment({}), (e) => e.code === 'STORE_NOT_CONNECTED');
});

test('plan prices and durations match the Onion app', () => {
  assert.equal(PLAN_DURATION_MS.daily, 24 * 3600e3);
  assert.equal(PLAN_DURATION_MS.yearly, 365 * 24 * 3600e3);
});
