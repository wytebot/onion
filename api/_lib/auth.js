// Verifies the app's Firebase ID token against Google's public certificates (no service account needed).
import crypto from 'node:crypto';

const CERTS = 'https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com';
let cache = { at: 0, certs: null };
async function googleCerts() {
  if (!cache.certs || Date.now() - cache.at > 3600e3) {
    const r = await fetch(CERTS);
    if (!r.ok) throw new Error('Could not load Google certificates');
    cache = { at: Date.now(), certs: await r.json() };
  }
  return cache.certs;
}

export class AuthError extends Error {}

export async function verifyUser(header, { certs = googleCerts, now = Date.now(), project = process.env.FIREBASE_PROJECT_ID || 'onion001' } = {}) {
  const parts = String(header || '').replace(/^Bearer /i, '').split('.');
  if (parts.length !== 3) throw new AuthError('Sign in first');
  let head, body;
  try { [head, body] = parts.slice(0, 2).map((p) => JSON.parse(Buffer.from(p, 'base64url'))); } catch { throw new AuthError('Invalid sign-in token'); }
  const cert = head.alg === 'RS256' ? (await certs())[head.kid] : null;
  if (!cert || !crypto.verify('RSA-SHA256', Buffer.from(`${parts[0]}.${parts[1]}`), cert, Buffer.from(parts[2], 'base64url'))) throw new AuthError('Invalid sign-in token');
  const s = now / 1000;
  if (body.aud !== project || body.iss !== `https://securetoken.google.com/${project}` || !body.sub || !(body.exp > s) || body.iat > s + 300) {
    throw new AuthError('Sign-in expired or for another project');
  }
  return { uid: body.sub, email: body.email || '' };
}
