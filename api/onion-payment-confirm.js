// Onion Pro payment confirmation. WyBuild calls this after it has re-fetched the charge from Flutterwave.
// WyBuild sends:
//   lookup  {action:'lookup', reference}                          -> {providerChargeId}
//   settle  {action:'settle', id, reference, status, amount, currency, customerEmail}
// Both carry header X-WyBuild-Webhook-Secret = ONION_WEBHOOK_SHARED_SECRET.
//
// The payment is trusted only through the amount, currency and reference of the pending Onion order.
// Non-2xx answers make WyBuild retry, so "not yet" cases answer 404 and never grant anything.
import crypto from 'node:crypto';
import { onionStore, connectOnionStore } from './onion-store.js';
import { createStore } from './_lib/store.js';

// Onion's sale prices (app/src/main/java/com/dfox/onion/data/Model.kt, PLANS). USD only.
export const PLAN_PRICES_USD = { daily: 0.5, weekly: 1, monthly: 3, yearly: 34 };
export const PLAN_DURATION_MS = {
  daily: 24 * 3600e3,
  weekly: 7 * 24 * 3600e3,
  monthly: 30 * 24 * 3600e3,
  yearly: 365 * 24 * 3600e3,
};
const REFERENCE_RE = /^onion[-_][A-Za-z0-9-]{8,100}$/i;
const TERMINAL_FAILURE = new Set(['failed', 'cancelled', 'canceled', 'declined', 'expired', 'rejected', 'voided']);

// Pro time stacks onto what is already paid for; it never shortens it.
export function nextExpiry(currentExpiry, now, durationMs) {
  const start = currentExpiry > now ? currentExpiry : now;
  return start + durationMs;
}

function sameSecret(given, expected) {
  if (typeof given !== 'string' || !expected) return false;
  const a = crypto.createHash('sha256').update(given).digest();
  const b = crypto.createHash('sha256').update(expected).digest();
  return crypto.timingSafeEqual(a, b);
}

/**
 * Pure decision logic. Returns { status, body }. Takes the store and clock as arguments so it can be tested.
 */
export async function confirmOnionPayment({ secretHeader, expectedSecret, body, store = onionStore, now = Date.now() }) {
  if (!expectedSecret) return { status: 500, body: { error: 'ONION_WEBHOOK_SHARED_SECRET is not configured' } };
  if (!sameSecret(secretHeader, expectedSecret)) return { status: 401, body: { error: 'Unauthorized' } };
  if (!body || typeof body !== 'object' || Array.isArray(body)) return { status: 400, body: { error: 'Body must be a JSON object' } };
  if (body.source !== 'wybuild-flutterwave-v4') return { status: 400, body: { error: 'Unknown source' } };

  const reference = String(body.reference || '');
  if (!REFERENCE_RE.test(reference)) return { status: 400, body: { error: 'Invalid reference' } };

  if (body.action === 'lookup') {
    const order = await store.findOrder(reference);
    if (!order?.providerChargeId) return { status: 404, body: { error: 'No charge recorded for this reference yet' } };
    return { status: 200, body: { providerChargeId: String(order.providerChargeId) } };
  }

  if (body.action !== 'settle') return { status: 400, body: { error: 'Unknown action' } };

  const status = String(body.status || '').toLowerCase();
  if (TERMINAL_FAILURE.has(status)) return { status: 200, body: { applied: false, reason: 'not_paid' } };
  if (status !== 'succeeded') return { status: 404, body: { error: 'Charge is not final yet' } }; // WyBuild retries

  const order = await store.findOrder(reference);
  if (!order) return { status: 404, body: { error: 'No pending order for this reference yet' } }; // WyBuild retries

  const plan = String(order.plan || '').toLowerCase();
  const price = PLAN_PRICES_USD[plan];
  if (!price || !order.login) return { status: 422, body: { error: 'Order is missing a valid plan or account' } };

  const currency = String(body.currency || '').toUpperCase();
  const amount = Number(body.amount);
  if (!['USD', 'NGN'].includes(currency) || currency !== order.currency) {
    return { status: 422, body: { error: 'Currency does not match the order' } };
  }
  // NGN orders store the price at checkout time; USD must still equal the plan price.
  const expected = currency === 'USD' ? price : Number(order.amount);
  if (!Number.isFinite(amount) || !(expected > 0) || Math.abs(amount - expected) > 0.005) {
    return { status: 422, body: { error: 'Amount does not match the plan price' } };
  }
  if (order.providerChargeId && String(order.providerChargeId) !== String(body.id)) {
    return { status: 409, body: { error: 'Charge does not match the order' } };
  }

  const result = await store.applyPayment({
    reference,
    login: order.login,
    plan,
    durationMs: PLAN_DURATION_MS[plan],
    chargeId: String(body.id || ''),
    amount,
    currency,
    now,
  });
  return { status: 200, body: { applied: !!result.applied, expiresAt: result.expiresAt } };
}

if (process.env.FIREBASE_SERVICE_ACCOUNT) connectOnionStore(createStore());

// Vercel Node.js function entry point.
export default async function handler(req, res) {
  const send = (status, body) => {
    res.statusCode = status;
    res.setHeader('Content-Type', 'application/json');
    res.setHeader('Cache-Control', 'no-store');
    res.end(JSON.stringify(body));
  };
  if (req.method !== 'POST') return send(405, { error: 'Method not allowed' });
  let body = req.body;
  if (typeof body === 'string') { try { body = JSON.parse(body); } catch { return send(400, { error: 'Body is not valid JSON' }); } }
  try {
    const out = await confirmOnionPayment({
      secretHeader: String(req.headers['x-wybuild-webhook-secret'] || ''),
      expectedSecret: process.env.ONION_WEBHOOK_SHARED_SECRET || '',
      body,
    });
    return send(out.status, out.body);
  } catch (e) {
    // Storage failures must be retried, so they answer 500 and grant nothing.
    console.error('Onion payment confirmation failed', e?.code || '', e?.message || e);
    return send(500, { error: 'Confirmation failed; retry delivery.' });
  }
}
