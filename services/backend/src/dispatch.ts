import { authenticatedRoutes, fail } from './http.ts';
import { validateDispatchConfig } from './dispatch-config.ts';

export const dispatch = authenticatedRoutes();

dispatch.get('/configuration', async (c) => {
  c.header('Cache-Control', 'private, no-cache');
  c.header('Vary', 'Authorization');
  const activated = await c.env.DB.prepare(
    `SELECT 1 FROM access_requests
     WHERE installation_uid=? AND activated_at IS NOT NULL LIMIT 1`,
  )
    .bind(c.get('uid'))
    .first();
  if (!activated) fail(403, 'activation_required');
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
