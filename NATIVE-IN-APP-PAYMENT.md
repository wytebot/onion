# Native Onion Pro checkout

The Android Pro screen now opens an Onion-styled Compose payment sheet instead of launching the hosted browser checkout. The sheet supports card entry, Flutterwave PIN and OTP authorization, pending-payment checks, and server-verified entitlement activation. Card/PIN fields are encrypted on-device with the public Flutterwave encryption key before the ticket-scoped `/api/billing/charge` request. No card values are persisted or logged.

The authenticated checkout endpoint returns a short-lived, single-order payment ticket and the public encryption key in addition to the legacy hosted checkout URL. The ticket remains HMAC-bound to the order and expires after 30 minutes. The backend still prices orders and verifies the final charge with Flutterwave before granting Pro.

Some issuers may require an additional bank/3-D Secure redirect. That issuer-mandated challenge can still open a secure external bank page; ordinary card, PIN and OTP flows remain in the Onion native sheet.

## Verification

- `node --test tests/*.test.mjs` covers billing, authorization, settlement and the native checkout ticket/key response.
- Android Gradle compilation was attempted, but this environment could not download Gradle 8.9 because `services.gradle.org` was unreachable. Run `./gradlew :app:compileDebugKotlin` in CI or an environment with the Gradle distribution cached.
