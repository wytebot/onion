import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { verifyUser } from '../api/_lib/auth.js';
import { createStore } from '../api/_lib/store.js';
import { checkout, status, history, pay, readTicket } from '../api/_lib/billing.js';
process.env.FLW_ENCRYPTION_KEY ||= Buffer.alloc(32, 7).toString('base64');

// In-memory stand-in for the parts of Firestore the store uses. Real transaction retries are Firestore's job.
function fake() {
  const data = new Map();
  const doc = (path) => ({
    path,
    get: async () => ({ exists: data.has(path), data: () => structuredClone(data.get(path)), ref: doc(path) }),
    update: async (v) => data.set(path, { ...data.get(path), ...v }),
    create: async (v) => { assert.ok(!data.has(path)); data.set(path, v); },
  });
  const set = (r, v) => data.set(r.path, v);
  const db = {
    collection: (c) => ({
      doc: (id) => doc(`${c}/${id}`),
      where: (field, _, value) => ({ get: async () => ({ docs: await Promise.all([...data].filter(([k, v]) => k.startsWith(`${c}/`) && v[field] === value).map(([k]) => doc(k).get())) }) }),
    }),
    runTransaction: (fn) => fn({ get: (r) => r.get(), set, update: (r, v) => data.set(r.path, { ...data.get(r.path), ...v }) }),
    batch: () => { const gone = []; return { delete: (r) => gone.push(r.path), commit: async () => gone.forEach((p) => data.delete(p)) }; },
  };
  return async () => db;
}

test('card, PIN, OTP, verified once, erase', async () => {
  const store = createStore(fake()); const user = { uid: 'u1', email: 'a@b.c' };
  let charge; const sent = [];
  const flw = async (method, path, body) => {
    sent.push(`${method} ${path}`);
    if (method === 'POST') charge = { id: 'chg_1', reference: body.reference, amount: 0.1, currency: 'USD', status: 'pending', next_action: { type: 'requires_pin' } };
    if (method === 'PUT' && body.authorization.type === 'pin') charge = { ...charge, next_action: { type: 'requires_otp' } };
    if (method === 'PUT' && body.authorization.type === 'otp') charge = { ...charge, status: 'succeeded', next_action: undefined };
    return { ok: true, body: { data: charge } };
  };
  const [code, c] = await checkout({ user, plan: 'daily', currency: 'USD', origin: 'https://x', store, now: 1000 });
  assert.equal(code, 200);
  const ticket = c.checkoutUrl.split('#')[1];
  assert.equal(readTicket(ticket, 2000), c.txRef);
  assert.equal(readTicket(`${ticket}x`, 2000), null);
  assert.equal(readTicket(ticket, 1000 + 31 * 60e3), null);
  const step = async (body) => (await pay({ body: { ticket, ...body }, origin: 'https://x', store, flw, now: 2000 }))[1].step;
  const enc = 'QUJDREVGR0g=';
  const card = { nonce: 'abcdefgh1234', encrypted_card_number: enc, encrypted_expiry_month: enc, encrypted_expiry_year: enc, encrypted_cvv: enc };
  assert.equal(await step({ step: 'card', first: 'Ada', last: 'Obi', card }), 'pin');
  assert.equal(await step({ step: 'pin', nonce: 'abcdefgh1234', encrypted_pin: enc }), 'otp');
  assert.equal(await step({ step: 'otp', code: '123456' }), 'wait', 'underpaid charge grants nothing');
  assert.equal((await status({ user, store, flw, now: 3000 }))[1].active, false);
  charge.amount = 0.5;
  assert.equal((await status({ user, store, flw, now: 3000 }))[1].expiresAt, 3000 + 86400e3);
  assert.equal((await status({ user, store, flw, now: 4000 }))[1].expiresAt, 3000 + 86400e3, 'not granted twice');
  assert.equal((await history({ user, store }))[1].transactions[0].status, 'paid');
  await store.erase('u1');
  assert.equal((await history({ user, store }))[1].transactions.length, 0);
});

test('token checks', async () => {
  const { privateKey, publicKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
  const enc = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
  const make = (aud) => {
    const head = `${enc({ alg: 'RS256', kid: 'k' })}.${enc({ aud, iss: `https://securetoken.google.com/${aud}`, sub: 'u', exp: 2000, iat: 1000 })}`;
    return `Bearer ${head}.${crypto.sign('RSA-SHA256', Buffer.from(head), privateKey).toString('base64url')}`;
  };
  const opts = { certs: async () => ({ k: publicKey.export({ type: 'spki', format: 'pem' }) }), now: 1500e3 };
  assert.equal((await verifyUser(make('onion001'), opts)).uid, 'u');
  await assert.rejects(verifyUser(make('other'), opts));
  await assert.rejects(verifyUser(make('onion001'), { ...opts, now: 3000e3 }));
  await assert.rejects(verifyUser('Bearer a.b.c', opts));
});

test('native checkout returns a one-order ticket and public encryption key', async () => {
  const previous = process.env.FLW_ENCRYPTION_KEY;
  process.env.FLW_ENCRYPTION_KEY = Buffer.alloc(32, 7).toString('base64');
  try {
    const store = createStore(fake());
    const [code, result] = await checkout({ user: { uid: 'native-user', email: 'native@example.com' }, plan: 'daily', currency: 'NGN', origin: 'https://onion.example', store, now: 10_000 });
    assert.equal(code, 200);
    assert.equal(result.paymentTicket, result.checkoutUrl.split('#')[1]);
    assert.equal(readTicket(result.paymentTicket, 10_001), result.txRef);
    assert.equal(result.encryptionKey, process.env.FLW_ENCRYPTION_KEY);
  } finally {
    if (previous === undefined) delete process.env.FLW_ENCRYPTION_KEY;
    else process.env.FLW_ENCRYPTION_KEY = previous;
  }
});
