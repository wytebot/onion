// Flutterwave sends the browser here; this hands control back to the app. It grants nothing.
export default function handler(req, res) {
  res.setHeader('Content-Type', 'text/html; charset=utf-8');
  res.end('<!doctype html><meta name="viewport" content="width=device-width"><title>Onion</title><p>Payment finished. <a href="onion://billing/return">Return to Onion</a></p><script>location.href="onion://billing/return"</script>');
}
