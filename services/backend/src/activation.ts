import { getOwned } from '@mymada/db/requests';
import {
  countFailure,
  redeem,
  consume,
  resend,
  recordResend,
  getResend,
} from '@mymada/db/activation';
import { authenticatedRoutes, fail, object, text, uuid } from './http.ts';
import { activationKeys, codeVerifier, linkVerifier } from '@mymada/delivery/activation';
import { batch } from 'reylo';
import { publicRequest } from './requests.ts';

export const activation = authenticatedRoutes();

activation.post('/:id/redeem', async (c) => {
  const id = c.req.param('id');
  const body = object(await c.req.json(), ['code', 'token']);
  const manual = body.code !== undefined;
  if (manual === (body.token !== undefined)) fail(400, 'invalid_payload');
  const value = text(manual ? body.code : body.token, manual ? 4 : 43);
  if (!(manual ? /^\d{4}$/ : /^[A-Za-z0-9_-]{43}$/).test(value)) fail(400, 'invalid_payload');
  const verifier = manual
    ? await codeVerifier((await activationKeys(c.env.ACTIVATION_KEY)).hmac, id, value)
    : await linkVerifier(value);
  const uid = c.get('uid');
  const now = Date.now();
  const attempt = { id, uid, verifier, kind: manual ? 'code' : 'link' };
  // Wrong codes consume the shared, persistent budget; valid links remain usable
  // after manual-code lockout. Every mutation rechecks ownership and SQL expiry.
  const [, activated] = await batch(c.env.DB, [
    countFailure.bindParams(attempt),
    redeem.bindParams({ ...attempt, now }),
    consume.bindParams({ id, now }),
  ]);
  const row = await getOwned.run(c.env.DB, { id, uid });
  if (!row) fail(404, 'not_found');
  if (!activated) fail(409, 'activation_unavailable');
  return c.json(publicRequest(row));
});

activation.post('/:id/resend', async (c) => {
  const body = object(await c.req.json(), ['id']);
  const retryId = text(body.id, 36).toLowerCase();
  if (!uuid.test(retryId)) fail(400, 'invalid_request_id');
  const id = c.req.param('id');
  const uid = c.get('uid');
  const now = Date.now();
  const [queued] = await batch(c.env.DB, [
    resend.bindParams({ id, uid, retryId, now, cutoff: now - 60_000 }),
    recordResend.bindParams({ id, retryId }),
  ]);
  if (!queued) {
    const own = await getOwned.run(c.env.DB, { id, uid });
    if (!own) fail(404, 'not_found');
    const retry = await getResend.run(c.env.DB, { id, retryId });
    if (!retry) fail(409, 'resend_unavailable');
  }
  return c.json({ queued: true }, 202);
});
