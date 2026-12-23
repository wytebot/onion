import { route } from '../_lib/http.js';
import { checkout } from '../_lib/billing.js';
export default route('POST', ({ body, ...ctx }) => checkout({ ...ctx, plan: String(body.plan || ''), currency: String(body.currency || 'USD') }));
