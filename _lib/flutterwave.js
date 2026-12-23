// Flutterwave v4: OAuth client credentials, then plain JSON calls. No card data is ever read or logged here.
import crypto from 'node:crypto';

const TOKEN_URL = 'https://idp.flutterwave.com/realms/flutterwave/protocol/openid-connect/token';
const live = () => process.env.FLW_ENV === 'live';
const base = () => process.env.FLW_BASE_URL || `https://api.flutterwave.cloud/${live() ? 'f4b/production' : 'developersandbox'}`;
let cached = { token: null, until: 0 };

async function token() {
  if (cached.token && Date.now() < cached.until) return cached.token;
  const { FLW_CLIENT_ID: id, FLW_CLIENT_SECRET: secret } = process.env;
  if (!id || !secret) throw new Error('FLW_CLIENT_ID / FLW_CLIENT_SECRET are not configured');
  const r = await fetch(TOKEN_URL, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ client_id: id, client_secret: secret, grant_type: 'client_credentials' }) });
  const j = await r.json().catch(() => ({}));
  if (!j.access_token) throw new Error(`Flutterwave sign-in failed (${r.status}). Check the keys match FLW_ENV`);
  cached = { token: j.access_token, until: Date.now() + Math.max(30, (j.expires_in || 600) - 60) * 1000 };
  return cached.token;
}

export async function flutterwave(method, path, body) {
  const headers = { Authorization: `Bearer ${await token()}`, 'Content-Type': 'application/json', 'X-Trace-Id': crypto.randomUUID() };
  if (method === 'POST') headers['X-Idempotency-Key'] = crypto.randomUUID();
  // Sandbox only: pick a test outcome, e.g. scenario:auth_pin&issuer:approved
  if (!live() && process.env.FLW_SCENARIO_KEY && method !== 'GET') headers['X-Scenario-Key'] = process.env.FLW_SCENARIO_KEY;
  const r = await fetch(base() + path, { method, headers, body: body && JSON.stringify(body) });
  return { ok: r.ok, status: r.status, body: await r.json().catch(() => null) };
}
