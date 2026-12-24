import crypto from 'node:crypto';
import { PLAN_PRICES_USD, PLAN_DURATION_MS } from '../onion-payment-confirm.js';
import { flutterwave } from './flutterwave.js';

export const usdNgn = () => Number(process.env.USD_NGN_RATE) || 1500;

const TICKET_MS = 30 * 60e3;
const mac = (text) => crypto.createHmac('sha256', `onion-pay:${process.env.FLW_CLIENT_SECRET || ''}`).update(text).digest('base64url');
// Lets the browser page act on one order only, for half an hour.
export const makeTicket = (ref, now = Date.now()) => { const body = `${ref}.${now + TICKET_MS}`; return `${body}.${mac(body)}`; };
export function readTicket(ticket, now = Date.now()) {
  const [ref, exp, sig] = String(ticket || '').split('.');
  const good = Buffer.from(mac(`${ref}.${exp}`));
  return sig && sig.length === good.length && crypto.timingSafeEqual(Buffer.from(sig), good) && Number(exp) > now ? ref : null;
}

export async function checkout({ user, plan, currency, origin, store, now = Date.now() }) {
  if (!Object.hasOwn(PLAN_PRICES_USD, plan) || !['USD', 'NGN'].includes(currency)) return [400, { message: 'Unknown plan or currency' }];
  if (!user.email) return [400, { message: 'Your Google account has no email address' }];
  if (!(process.env.FLW_ENCRYPTION_KEY || '').trim()) return [500, { message: 'FLW_ENCRYPTION_KEY is missing on the server' }];
  if (!(await store.allow(user.uid, 8, 600))) return [429, { message: 'Too many attempts. Wait a few minutes' }];
  const amount = currency === 'USD' ? PLAN_PRICES_USD[plan] : Math.round(PLAN_PRICES_USD[plan] * usdNgn());
  const reference = `onion-${crypto.randomBytes(12).toString('hex')}`;
  await store.createOrder({ reference, login: user.uid, email: user.email, plan, currency, amount, status: 'pending', createdAt: now });
  const paymentTicket = makeTicket(reference, now);
  return [200, { checkoutUrl: `${origin}/api/billing/pay#${paymentTicket}`, txRef: reference, paymentTicket, encryptionKey: (process.env.FLW_ENCRYPTION_KEY || '').trim() }];
}

// Grants Pro only for what Flutterwave itself reports about the charge stored on the order.
export async function settle({ order, store, flw = flutterwave, now = Date.now() }) {
  if (order.status === 'paid') return 'paid';
  if (!order.providerChargeId) return 'pending';
  const d = (await flw('GET', `/charges/${encodeURIComponent(order.providerChargeId)}`)).body?.data;
  if (d?.status === 'failed') return 'failed';
  if (d?.status !== 'succeeded' || d.reference !== order.reference || d.currency !== order.currency || !(Number(d.amount) >= order.amount - 0.005)) return 'pending';
  await store.applyPayment({ reference: order.reference, login: order.login, plan: order.plan, durationMs: PLAN_DURATION_MS[order.plan], chargeId: String(d.id), now });
  return 'paid';
}

export async function reconcile({ uid, store, flw, now = Date.now() }) {
  const pending = (await store.orders(uid, 10)).filter((o) => o.status === 'pending' && o.providerChargeId && now - o.createdAt < 3 * 86400e3);
  for (const order of pending) await settle({ order, store, flw, now });
}

const ENCRYPTED = /^[A-Za-z0-9+/=]{8,200}$/;
const NONCE = /^[A-Za-z0-9]{12}$/;
const clean = (v, max) => String(v || '').replace(/[^\p{L}\p{M}' .-]/gu, '').trim().slice(0, max);

// What the card page should show next.
async function nextStep({ order, data, store, flw, now }) {
  const a = data?.next_action || {};
  if (data?.status === 'succeeded') return { step: (await settle({ order, store, flw, now })) === 'paid' ? 'done' : 'wait' };
  if (data?.status === 'failed') return { step: 'failed', message: data.issuer_response?.type || 'The bank declined this payment' };
  if (a.type === 'requires_pin') return { step: 'pin' };
  if (a.type === 'requires_otp') return { step: 'otp' };
  if (a.type === 'redirect_url' && /^https:\/\//.test(a.redirect_url?.url || '')) return { step: 'redirect', url: a.redirect_url.url };
  if (a.type === 'requires_additional_fields') return { step: 'failed', message: 'This card needs a billing address, which is not supported yet. Try another card' };
  return { step: 'wait', message: a.payment_instruction?.note };
}

export async function pay({ body, origin, store, flw = flutterwave, now = Date.now() }) {
  const reference = readTicket(body.ticket, now);
  if (!reference) return [401, { message: 'This payment page expired. Start again from the app' }];
  const order = await store.findOrder(reference);
  if (!order) return [404, { message: 'Order not found' }];
  if (order.status === 'paid') return [200, { step: 'done' }];
  const reply = async (r) => {
    if (!r.ok || !r.body?.data) {
      // Error fields only, never the request: it carries card data.
      const e = r.body?.error || {};
      const fields = (e.validation_errors || []).map((v) => `${v.field_name}: ${v.message}`).join('; ');
      console.error('flutterwave', r.status, e.type, e.code, e.message || r.body?.message, fields);
      const why = [e.message || r.body?.message || 'Flutterwave could not process this', fields].filter(Boolean).join(' - ');
      return [502, { message: `${why} (HTTP ${r.status}${e.code ? `, code ${e.code}` : ''})` }];
    }
    return [200, await nextStep({ order, data: r.body.data, store, flw, now })];
  };

  if (body.step === 'info') return [200, { step: order.providerChargeId ? 'resume' : 'card', amount: order.amount, currency: order.currency, plan: order.plan }];
  if (body.step === 'check') {
    if (!order.providerChargeId) return [200, { step: 'card' }];
    return reply(await flw('GET', `/charges/${encodeURIComponent(order.providerChargeId)}`));
  }
  // Card, PIN and OTP tries are limited, so the page can't be used to test stolen cards.
  if (!(await store.allow(`pay:${order.login}`, 12, 900))) return [429, { message: 'Too many attempts. Wait 15 minutes' }];

  if (body.step === 'card') {
    if (order.providerChargeId) return [409, { message: 'A payment was already started. Go back to the app and choose the plan again' }];
    const c = body.card || {};
    const fields = ['encrypted_card_number', 'encrypted_expiry_month', 'encrypted_expiry_year', 'encrypted_cvv'];
    if (!NONCE.test(c.nonce) || !fields.every((f) => ENCRYPTED.test(c[f]))) return [400, { message: 'Card details were not encrypted correctly' }];
    const first = clean(body.first, 50); const last = clean(body.last, 50);
    if (!first || !last) return [400, { message: 'Enter the name on the card' }];
    const r = await flw('POST', '/orchestration/direct-charges', {
      amount: order.amount, currency: order.currency, reference,
      redirect_url: `${origin}/api/billing/return`,
      customer: { email: order.email, name: { first, last } },
      payment_method: { type: 'card', card: Object.fromEntries(['nonce', ...fields].map((f) => [f, c[f]])) },
    });
    if (r.body?.data?.id) { order.providerChargeId = String(r.body.data.id); await store.updateOrder(reference, { providerChargeId: order.providerChargeId }); }
    return reply(r);
  }
  if (!order.providerChargeId) return [409, { message: 'Enter your card first' }];
  let authorization;
  if (body.step === 'pin' && NONCE.test(body.nonce) && ENCRYPTED.test(body.encrypted_pin)) authorization = { type: 'pin', pin: { nonce: body.nonce, encrypted_pin: body.encrypted_pin } };
  if (body.step === 'otp' && /^\d{4,10}$/.test(body.code)) authorization = { type: 'otp', otp: { code: body.code } };
  if (!authorization) return [400, { message: 'Check what you entered' }];
  return reply(await flw('PUT', `/charges/${encodeURIComponent(order.providerChargeId)}`, { authorization }));
}

export async function status({ user, store, flw, now = Date.now() }) {
  await reconcile({ uid: user.uid, store, flw, now }).catch((e) => console.error('reconcile', e.message));
  const e = await store.entitlement(user.uid);
  return [200, { active: e.expiresAt > now, plan: e.plan, expiresAt: e.expiresAt, serverTime: now, usdNgnRate: usdNgn() }];
}

export async function history({ user, store }) {
  const transactions = (await store.orders(user.uid)).map((o) => ({
    reference: o.reference, plan: o.plan, amount: o.amount, currency: o.currency, status: o.status,
    createdAt: o.createdAt, paidAt: o.paidAt || 0, expiresAt: o.expiresAt || 0,
  }));
  return [200, { transactions }];
}
