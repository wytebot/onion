# Onion payment confirmation endpoint

**URL (set in WyBuild as `ONION_PAYMENT_CONFIRM_URL`):**
`https://onion-seven-eta.vercel.app/api/onion-payment-confirm`

**Shared secret:** `ONION_WEBHOOK_SHARED_SECRET` must be the same value in WyBuild and in this project's Vercel environment. Requests without it get 401.

## Before it can grant Pro

1. **Connect the store.** `api/onion-store.js` throws until `connectOnionStore()` receives an implementation. Implement `findOrder(reference)` and `applyPayment({...})` on the same storage that `/api/billing/status` reads. `applyPayment` must be atomic per reference, so a repeated settlement grants time once.
2. **Have checkout write the pending order** when it creates a Flutterwave charge, with at least:
   `{ reference, login, plan ('daily'|'weekly'|'monthly'|'yearly'), currency: 'USD', amount, providerChargeId, status: 'pending' }`.
   The `reference` must start with `onion_`. Set `providerChargeId` as soon as Flutterwave returns the charge id.
3. **USD only.** NGN settlements are refused with 422 until the naira rule is defined.

## What it checks
- Shared secret, compared in constant time.
- Reference format and that a pending order exists.
- Status `succeeded`. Failed charges are acknowledged without granting anything.
- Amount equals the Onion plan price (Daily $0.50, Weekly $1, Monthly $3, Yearly $34) and currency is USD.
- The charge id matches the one recorded on the order.
- Time stacks onto unexpired Pro and never shortens it.

## Responses
- `200` `{ applied: true|false, expiresAt }`: done. `applied: false` means it was already applied.
- `404`: not final yet or no order yet. WyBuild retries.
- `422` / `409`: refused. Check the order.
- `500`: storage problem or store not connected. WyBuild retries.

## Tests
`node --test tests/onion-payment-confirm.test.mjs` (14 tests, in-memory store).
