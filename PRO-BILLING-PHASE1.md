# Onion Pro billing — Phase 1 native changes

This phase aligns the native Pro client with the web billing contract.

## Included

- Four web-matched plans: Daily $0.50 / 1 day, Weekly $1 / 7 days, Monthly $3 / 30 days, Yearly $34 / 365 days.
- USD is the default checkout currency; NGN uses the server-provided USD/NGN rate.
- Checkout sends only plan, currency, and a native-client return hint. The server remains responsible for pricing and order creation.
- Hosted checkout returns to `onion://billing/return`; the activity resumes and asks the server to reconcile the pending order.
- Pending checkout metadata is persisted locally for recovery after process death. A local pending record never grants Pro.
- Server-confirmed entitlement is cached using Android Keystore AES-GCM encryption with an expiry and a monotonic server-time high-water mark. Offline cache is display-only.
- Every premium mix export now requires a fresh successful `/api/billing/status` response. Offline or cached entitlement cannot authorize export.
- Added account-scoped `GET /api/billing/history` and native payment-history display (transaction references, amount, currency, state, timestamps).
- Added authenticated `POST /api/account/delete` to remove the user's billing orders, entitlement, open-order records, customer mapping, and billing rate-limit records before the native client deletes the Firebase identity.
- Native account deletion now fails closed if the server endpoint is missing or unavailable.

## Server endpoints

- `POST /api/billing/checkout`
- `GET /api/billing/status`
- `GET /api/billing/history`
- `POST /api/account/delete`
- Existing `POST /api/billing/wybuild-confirmation` remains the webhook-forwarding contract.

## Configuration

Keep all private credentials in the Onion Vercel project. The Android build only needs its existing public API URL, Firebase web API key, and Google web client ID. Do not add Flutterwave secret keys or Firebase Admin credentials to Gradle properties or the APK.

The native return URI is a custom URI scheme. Verify the complete hosted-checkout redirect in Flutterwave sandbox before enabling live payments; if the provider or browser rejects a non-HTTPS redirect URI, switch to a verified HTTPS Android App Link and publish the matching Digital Asset Links file for the production signing certificate.

## Not included in this phase

- Native direct-card entry with Flutterwave v4 PIN/OTP steps. Native continues to use the hosted checkout flow, so the v4 client secrets/encryption key are not required for this implementation.
- Provider-issued receipt URLs/PDFs; the current stored hosted-checkout contract provides transaction references and payment metadata, not a downloadable receipt.
- Live payment validation with production credentials and physical-device end-to-end testing.
