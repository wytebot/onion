import test from 'node:test';
import assert from 'node:assert/strict';
import { flutterwaveBaseUrl } from '../api/_lib/flutterwave.js';

test('Flutterwave v4 selects the documented sandbox host by default', () => {
  assert.equal(flutterwaveBaseUrl({}), 'https://developersandbox-api.flutterwave.com');
});

test('Flutterwave v4 selects the documented production host in live mode', () => {
  assert.equal(flutterwaveBaseUrl({ FLW_ENV: 'live' }), 'https://f4bexperience.flutterwave.com');
});

test('rejects the incorrect legacy sandbox URL', () => {
  assert.throws(() => flutterwaveBaseUrl({ FLW_BASE_URL: 'https://api.flutterwave.cloud/developersandbox' }), /not a recognized/);
});

test('prevents accidentally sending live credentials to the sandbox', () => {
  assert.throws(() => flutterwaveBaseUrl({ FLW_ENV: 'live', FLW_BASE_URL: 'https://developersandbox-api.flutterwave.com' }), /points to the sandbox/);
});
