import { route } from '../_lib/http.js';
export default route('POST', async ({ user, store }) => { await store.erase(user.uid); return [200, { deleted: true }]; });
