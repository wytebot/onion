import { verifyUser, AuthError } from './auth.js';
import { createStore } from './store.js';

// Shared wrapper: method check, sign-in, JSON replies. Errors carry "message", which the app shows.
export function route(method, action) {
  return async (req, res) => {
    const send = (code, body) => {
      res.statusCode = code;
      res.setHeader('Content-Type', 'application/json');
      res.setHeader('Cache-Control', 'no-store');
      res.end(JSON.stringify(body));
    };
    if (req.method !== method) return send(405, { message: 'Method not allowed' });
    try {
      const user = await verifyUser(req.headers.authorization);
      let body = req.body || {};
      if (typeof body === 'string') body = JSON.parse(body);
      const origin = process.env.PUBLIC_BASE_URL || `https://${req.headers.host}`;
      return send(...(await action({ user, body, origin, store: createStore() })));
    } catch (e) {
      if (e instanceof AuthError) return send(401, { message: e.message });
      console.error(e);
      return send(500, { message: `Server error: ${e.message}` });
    }
  };
}
