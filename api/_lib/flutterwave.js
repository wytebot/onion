// Flutterwave v4 OAuth transport. Never log request bodies: direct-charge bodies contain
// encrypted card data and authorization requests contain encrypted PINs.
import crypto from 'node:crypto';

const TOKEN_URL = 'https://idp.flutterwave.com/realms/flutterwave/protocol/openid-connect/token';
const isLiveEnv = (value) => ['live', 'production'].includes(String(value || '').toLowerCase());
const live = () => isLiveEnv(process.env.FLW_ENV);

// v4 uses different hosts for sandbox and production. Do not use the legacy
// api.flutterwave.cloud/... path for the Orchestrator API.
export function flutterwaveBaseUrl(env = process.env) {
  const isLive = isLiveEnv(env.FLW_ENV);
  const configured = String(env.FLW_BASE_URL || '').trim();
  const fallback = isLive
    ? 'https://f4bexperience.flutterwave.com'
    : 'https://developersandbox-api.flutterwave.com';
  const value = (configured || fallback).replace(/\/+$/, '');
  const allowed = new Set([
    'https://developersandbox-api.flutterwave.com',
    'https://f4bexperience.flutterwave.com',
    'https://api.flutterwave.cloud/f4b/production',
  ]);
  if (!allowed.has(value)) throw new Error('FLW_BASE_URL is not a recognized Flutterwave v4 API host');
  if (isLive && value === 'https://developersandbox-api.flutterwave.com') {
    throw new Error('FLW_ENV is live but FLW_BASE_URL points to the sandbox');
  }
  if (!isLive && value === 'https://f4bexperience.flutterwave.com') {
    throw new Error('FLW_ENV is sandbox but FLW_BASE_URL points to production');
  }
  return value;
}

let cached = { token: null, until: 0 };

async function token() {
  if (cached.token && Date.now() < cached.until) return cached.token;
  const { FLW_CLIENT_ID: id, FLW_CLIENT_SECRET: secret } = process.env;
  if (!id || !secret) throw new Error('FLW_CLIENT_ID / FLW_CLIENT_SECRET are not configured');
  const r = await fetch(TOKEN_URL, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ client_id: id, client_secret: secret, grant_type: 'client_credentials' }),
  });
  const j = await r.json().catch(() => ({}));
  if (!r.ok || !j.access_token) {
    throw new Error(`Flutterwave authentication failed (HTTP ${r.status}). Check the v4 client credentials and environment`);
  }
  cached = { token: j.access_token, until: Date.now() + Math.max(30, (j.expires_in || 600) - 60) * 1000 };
  return cached.token;
}

export async function flutterwave(method, path, body) {
  const headers = {
    Authorization: `Bearer ${await token()}`,
    'Content-Type': 'application/json',
    // Flutterwave requires an alphanumeric trace ID (UUID hyphens are not valid).
    'X-Trace-Id': crypto.randomUUID().replaceAll('-', ''),
  };
  if (method === 'POST') headers['X-Idempotency-Key'] = crypto.randomUUID().replaceAll('-', '');
  if (!live() && process.env.FLW_SCENARIO_KEY && method !== 'GET') {
    headers['X-Scenario-Key'] = process.env.FLW_SCENARIO_KEY;
  }
  const r = await fetch(`${flutterwaveBaseUrl()}${path}`, {
    method,
    headers,
    body: body && JSON.stringify(body),
  });
  return { ok: r.ok, status: r.status, body: await r.json().catch(() => null) };
}
