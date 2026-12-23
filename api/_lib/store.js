// Billing storage in Firestore, written only by the server (Admin SDK). Set FIREBASE_SERVICE_ACCOUNT in Vercel.
let dbPromise;
export function firestore() {
  dbPromise ||= (async () => {
    const raw = process.env.FIREBASE_SERVICE_ACCOUNT;
    if (!raw) throw new Error('FIREBASE_SERVICE_ACCOUNT is not configured');
    const { initializeApp, getApps, cert } = await import('firebase-admin/app');
    const { getFirestore } = await import('firebase-admin/firestore');
    // Accepts the key file's JSON as it is, or base64 of it.
    const key = JSON.parse(raw.trim().startsWith('{') ? raw : Buffer.from(raw, 'base64').toString());
    return getFirestore(getApps()[0] || initializeApp({ credential: cert(key) }));
  })();
  return dbPromise;
}

export function createStore(connect = firestore) {
  const orderDoc = (db, ref) => db.collection('onionOrders').doc(ref);
  const userDoc = (db, uid) => db.collection('onionUsers').doc(uid);
  const rateDoc = (db, uid) => db.collection('onionRates').doc(uid);
  const userOrders = async (db, uid) => (await db.collection('onionOrders').where('login', '==', uid).get()).docs;
  return {
    async findOrder(ref) {
      const snap = await orderDoc(await connect(), ref).get();
      return snap.exists ? snap.data() : null;
    },
    async createOrder(order) {
      await orderDoc(await connect(), order.reference).create(order);
    },
    async updateOrder(ref, patch) {
      await orderDoc(await connect(), ref).update(patch);
    },
    // One transaction, so a reference can only ever add time once. Paid time stacks.
    async applyPayment({ reference, login, plan, durationMs, chargeId, now }) {
      const db = await connect();
      return db.runTransaction(async (tx) => {
        const order = await tx.get(orderDoc(db, reference));
        if (!order.exists) throw new Error('Order not found');
        if (order.data().status === 'paid') return { applied: false, expiresAt: order.data().expiresAt };
        const user = await tx.get(userDoc(db, login));
        const expiresAt = Math.max(user.exists ? user.data().expiresAt || 0 : 0, now) + durationMs;
        tx.set(userDoc(db, login), { plan, expiresAt, updatedAt: now });
        tx.update(orderDoc(db, reference), { status: 'paid', paidAt: now, expiresAt, chargeId });
        return { applied: true, expiresAt };
      });
    },
    async entitlement(uid) {
      const snap = await userDoc(await connect(), uid).get();
      const d = snap.exists ? snap.data() : {};
      return { plan: d.plan || null, expiresAt: d.expiresAt || 0 };
    },
    // Sorted here rather than in the query, so no composite index is needed.
    async orders(uid, limit = 50) {
      const docs = await userOrders(await connect(), uid);
      return docs.map((d) => d.data()).sort((a, b) => b.createdAt - a.createdAt).slice(0, limit);
    },
    async allow(uid, max, seconds, now = Date.now()) {
      const db = await connect();
      return db.runTransaction(async (tx) => {
        const snap = await tx.get(rateDoc(db, uid));
        const old = snap.exists && snap.data().resetAt > now ? snap.data() : { count: 0, resetAt: now + seconds * 1000 };
        tx.set(rateDoc(db, uid), { count: old.count + 1, resetAt: old.resetAt });
        return old.count < max;
      });
    },
    async erase(uid) {
      const db = await connect();
      const refs = [...(await userOrders(db, uid)).map((d) => d.ref), userDoc(db, uid), rateDoc(db, uid)];
      for (let i = 0; i < refs.length; i += 400) {
        const batch = db.batch();
        refs.slice(i, i + 400).forEach((r) => batch.delete(r));
        await batch.commit();
      }
    },
  };
}
