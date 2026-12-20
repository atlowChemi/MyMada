import { authenticatedRoutes, fail, object } from './http.ts';
import { validateDispatchConfig } from './dispatch-config.ts';
import { requireGrant } from './access.ts';
import { batch } from 'reylo';
import grantAccess from './queries/dispatch/grant-access.sql';
import updateRevision from './queries/dispatch/update-revision.sql';

export const dispatch = authenticatedRoutes();

// Automatic volunteer detection is client-reported, for fresh installs and upgrades.
// This grants dispatch access only; it does not fabricate activation history.
dispatch.post('/access', async (c) => {
  const body = object(await c.req.json(), ['volunteer']);
  if (body.volunteer !== true) fail(400, 'invalid_payload');
  const uid = c.get('uid');
  await batch(c.env.DB, [
    grantAccess.bindParams({ uid }),
    updateRevision.bindParams({ uid, revision: crypto.randomUUID() }),
  ]);
  c.header('Cache-Control', 'no-store');
  return c.body(null, 204);
});

dispatch.get('/configuration', async (c) => {
  c.header('Cache-Control', 'private, no-cache');
  c.header('Vary', 'Authorization');
  await requireGrant(c.env.DB, c.get('uid'), 'dispatch:read');
  const stored = await c.env.DISPATCH_CONFIG?.get('dispatch-v1.json');
  if (!stored || stored.size > 8192) fail(503, 'dispatch_configuration_unavailable');
  const content = await stored.text();
  try {
    validateDispatchConfig(content);
  } catch {
    fail(503, 'dispatch_configuration_unavailable');
  }
  c.header('ETag', stored.httpEtag);
  const matches = c.req
    .header('If-None-Match')
    ?.split(',')
    .some((tag) => {
      const candidate = tag.trim();
      return candidate === '*' || candidate.replace(/^W\//, '') === stored.httpEtag;
    });
  // Authorization and validation precede 304, including for a previously cached file.
  if (matches) return c.body(null, 304);
  return c.body(content, 200, { 'Content-Type': 'application/json; charset=utf-8' });
});
