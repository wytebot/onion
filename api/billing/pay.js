// The card page. Card number, expiry, CVV and PIN are encrypted here, in the browser, before anything is sent.
const PAGE = `<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Onion Pro payment</title>
<style>body{font:16px system-ui;background:#000;color:#eee;margin:0;padding:24px;max-width:420px}input,button{box-sizing:border-box;width:100%;font:inherit;padding:14px;margin:6px 0;border-radius:10px;border:1px solid #444;background:#151517;color:#eee}button{background:#bc4cc2;border:0;font-weight:700}button:disabled{opacity:.5}.row{display:flex;gap:8px}#msg{color:#f9a}a{color:#d27bd8}</style>
<h2>Onion Pro</h2><p id="sum">Loading…</p><p id="msg" role="alert"></p>
<form id="card" hidden autocomplete="on">
<input id="first" placeholder="First name" autocomplete="cc-given-name" required><input id="last" placeholder="Last name" autocomplete="cc-family-name" required>
<input id="num" placeholder="Card number" inputmode="numeric" autocomplete="cc-number" required>
<div class="row"><input id="mm" placeholder="MM" inputmode="numeric" autocomplete="cc-exp-month" maxlength="2" required><input id="yy" placeholder="YY" inputmode="numeric" autocomplete="cc-exp-year" maxlength="4" required><input id="cvv" placeholder="CVV" inputmode="numeric" autocomplete="cc-csc" maxlength="4" type="password" required></div>
<button>Pay</button></form>
<form id="pin" hidden><p>Enter your card PIN</p><input id="pinv" inputmode="numeric" type="password" maxlength="6" autocomplete="off" required><button>Continue</button></form>
<form id="otp" hidden><p>Enter the code your bank sent you</p><input id="otpv" inputmode="numeric" maxlength="10" autocomplete="one-time-code" required><button>Confirm</button></form>
<form id="wait" hidden><p>Waiting for your bank to confirm.</p><button>Check again</button></form>
<p id="done" hidden>Payment received. <a href="onion://billing/return">Return to Onion</a></p>
<p><small>One-time payment. No automatic renewal. Your card is not saved.</small></p>
<script>
const KEY = __KEY__, ticket = location.hash.slice(1), $ = (id) => document.getElementById(id);
const b64 = (u) => btoa(String.fromCharCode(...u));
const newNonce = () => Array.from(crypto.getRandomValues(new Uint8Array(12)), (n) => 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789'[n % 55]).join('');
async function seal(text, nonce) {
  const key = await crypto.subtle.importKey('raw', Uint8Array.from(atob(KEY), (c) => c.charCodeAt(0)), 'AES-GCM', false, ['encrypt']);
  return b64(new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv: new TextEncoder().encode(nonce) }, key, new TextEncoder().encode(text))));
}
function show(step) { for (const id of ['card', 'pin', 'otp', 'wait', 'done']) $(id).hidden = id !== step; }
async function call(body) {
  const r = await fetch('/api/billing/charge', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ticket, ...body }) });
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(j.message || 'Something went wrong (' + r.status + ')');
  return j;
}
function act(j) {
  $('msg').textContent = j.message || '';
  if (j.step === 'redirect') { location.href = j.url; return; }
  if (j.step === 'failed') { show(''); $('msg').textContent = j.message + '. Go back to the app and choose a plan to try again.'; return; }
  show(j.step);
  if (j.step === 'done') location.href = 'onion://billing/return';
}
function on(id, make) {
  $(id).onsubmit = async (e) => {
    e.preventDefault(); const button = e.target.querySelector('button'); button.disabled = true; $('msg').textContent = '';
    try { act(await call(await make())); } catch (err) { $('msg').textContent = err.message; }
    button.disabled = false;
  };
}
on('card', async () => {
  const nonce = newNonce(), digits = (id) => $(id).value.replace(/\\D/g, '');
  const card = { nonce, encrypted_card_number: await seal(digits('num'), nonce), encrypted_expiry_month: await seal(digits('mm').padStart(2, '0'), nonce), encrypted_expiry_year: await seal(digits('yy').slice(-2), nonce), encrypted_cvv: await seal(digits('cvv'), nonce) };
  return { step: 'card', first: $('first').value, last: $('last').value, card };
});
on('pin', async () => { const nonce = newNonce(); const out = { step: 'pin', nonce, encrypted_pin: await seal($('pinv').value, nonce) }; $('pinv').value = ''; return out; });
on('otp', async () => ({ step: 'otp', code: $('otpv').value.trim() }));
on('wait', async () => ({ step: 'check' }));
call({ step: 'info' }).then(async (j) => {
  if (j.step === 'done') return act(j);
  $('sum').textContent = j.plan + ' plan: ' + j.currency + ' ' + j.amount;
  act(j.step === 'resume' ? await call({ step: 'check' }) : j);
}).catch((e) => { $('sum').textContent = ''; $('msg').textContent = e.message; });
</script></html>`;

export default function handler(req, res) {
  const key = (process.env.FLW_ENCRYPTION_KEY || '').trim();
  res.setHeader('Content-Type', 'text/html; charset=utf-8');
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('Referrer-Policy', 'no-referrer');
  res.setHeader('X-Frame-Options', 'DENY');
  res.setHeader('Content-Security-Policy', "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'");
  let keyBytes;
  try { keyBytes = Buffer.from(key, 'base64'); } catch { keyBytes = Buffer.alloc(0); }
  if (!key || keyBytes.length !== 32 || keyBytes.toString('base64').replace(/=+$/, '') !== key.replace(/=+$/, '')) {
    res.statusCode = 500; return res.end('FLW_ENCRYPTION_KEY must be the Base64-encoded 32-byte Flutterwave v4 AES-256-GCM key');
  }
  res.end(PAGE.replace('__KEY__', JSON.stringify(key)));
}
