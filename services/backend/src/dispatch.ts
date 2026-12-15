import { authenticatedRoutes, fail, object } from './http.ts';
import { validateDispatchConfig } from './dispatch-config.ts';
import { requireDispatchRead } from './access.ts';

export const dispatch = authenticatedRoutes();

// Maintainer-approved compatibility policy: this is a client assertion, not proof
// of volunteer status. Keep it separate from activation and administrator grants.
dispatch.post('/legacy-access', async (c) => {
  const body = object(await c.req.json(), ['legacyUnlocked']);
  if (body.legacyUnlocked !== true) fail(400, 'invalid_payload');
  await c.env.DB.prepare(
    'INSERT INTO dispatch_legacy_access(installation_uid, granted_at) VALUES (?, ?) ON CONFLICT DO NOTHING',
  )
    .bind(c.get('uid'), Date.now())
    .run();
  c.header('Cache-Control', 'no-store');
  return c.body(null, 204);
});

dispatch.get('/configuration', async (c) => {
  c.header('Cache-Control', 'private, no-cache');
  c.header('Vary', 'Authorization');
  await requireDispatchRead(c.env.DB, c.get('uid'));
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
