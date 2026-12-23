// Called by the card page. The signed ticket stands in for sign-in and only covers one order.
import { pay } from '../_lib/billing.js';
import { createStore } from '../_lib/store.js';

export default async function handler(req, res) {
  const send = (code, body) => { res.statusCode = code; res.setHeader('Content-Type', 'application/json'); res.setHeader('Cache-Control', 'no-store'); res.end(JSON.stringify(body)); };
  if (req.method !== 'POST') return send(405, { message: 'Method not allowed' });
  try {
    const body = typeof req.body === 'string' ? JSON.parse(req.body) : req.body || {};
    const origin = process.env.PUBLIC_BASE_URL || `https://${req.headers.host}`;
    return send(...(await pay({ body, origin, store: createStore() })));
  } catch (e) {
    console.error('charge', e.message); // never log the request body
    return send(500, { message: `Server error: ${e.message}` });
  }
}
