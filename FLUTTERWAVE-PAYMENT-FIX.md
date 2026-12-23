# Flutterwave v4 payment fix

## What was corrected

- The sandbox default now targets `https://developersandbox-api.flutterwave.com` (the previous `api.flutterwave.cloud/developersandbox` URL was not the documented v4 sandbox host).
- Live mode now defaults to `https://f4bexperience.flutterwave.com`.
- `FLW_BASE_URL` overrides are restricted to recognized Flutterwave v4 hosts and mismatched sandbox/live settings fail clearly.
- `X-Trace-Id` is now a 32-character alphanumeric value. The old UUID included hyphens, while Flutterwave's v4 header specification requires alphanumeric characters.
- The browser payment page now validates that `FLW_ENCRYPTION_KEY` decodes to exactly 32 bytes for AES-256-GCM before rendering.
- Added transport regression tests; existing billing and payment-confirmation tests remain passing.

## Required Vercel environment variables

Set these in the Onion Vercel project (not in Android/Gradle):

- `FLW_ENV`: `sandbox` while testing, `live` (or `production`) for real payments.
- `FLW_CLIENT_ID`: v4 Client ID for the same environment.
- `FLW_CLIENT_SECRET`: v4 Client Secret for the same environment.
- `FLW_ENCRYPTION_KEY`: Flutterwave v4 Base64 AES-256-GCM encryption key; it must decode to 32 bytes.
- `PUBLIC_BASE_URL`: the canonical HTTPS Onion deployment URL.
- Existing Firebase/store and billing secrets required by the app.

Remove any stale `FLW_BASE_URL` value unless you deliberately need an override. If used, sandbox must be `https://developersandbox-api.flutterwave.com` and production must be `https://f4bexperience.flutterwave.com`.

## Validation performed

Run from the repository root:

```sh
node --test tests/*.test.mjs
```

All 20 tests passed in this workspace. This does not replace a live Flutterwave sandbox transaction: deploy with matching sandbox credentials and use Flutterwave's official sandbox test card/scenario. Never test with a real customer's card details.
