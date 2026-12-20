// Storage for Onion billing. The endpoint talks only to this interface, so the same storage can serve
// /api/billing/status, checkout and this confirmation endpoint.
//
// Every method must be atomic per reference. applyPayment must grant time at most once per reference, even when
// Flutterwave or WyBuild deliver the same settlement several times.
//
//   findOrder(reference)  -> { reference, login, plan, currency, amount, providerChargeId?, status } | null
//   applyPayment({ reference, login, plan, durationMs, chargeId, amount, currency, now })
//                         -> { applied: boolean, expiresAt: number }
//
// Until connectOnionStore() is given a real implementation, every call throws, so nothing is granted
// and WyBuild keeps retrying the delivery.

let connected = null;

export function connectOnionStore(store) {
  connected = store;
}

function notConnected() {
  throw Object.assign(new Error('Onion billing store is not connected. Call connectOnionStore() in api/onion-store.js.'), { status: 500, code: 'STORE_NOT_CONNECTED' });
}

// Async, so an unconnected store always rejects (never throws synchronously).
export const onionStore = {
  findOrder: async (reference) => (connected ? connected.findOrder(reference) : notConnected()),
  applyPayment: async (payment) => (connected ? connected.applyPayment(payment) : notConnected()),
};
