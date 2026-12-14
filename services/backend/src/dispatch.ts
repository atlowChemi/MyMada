import { authenticatedRoutes, fail } from './http.ts';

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
  let value: unknown;
  try {
    value = JSON.parse(content);
  } catch {
    fail(503, 'dispatch_configuration_unavailable');
  }
  if (!value || typeof value !== 'object' || Array.isArray(value))
    fail(503, 'dispatch_configuration_unavailable');
  const config = value as Record<string, unknown>;
  // These positions are the installed Android merhav indices; never reorder them.
  if (
    Object.keys(config).some((key) => key !== 'version' && key !== 'phones') ||
    config.version !== 1 ||
    !Array.isArray(config.phones) ||
    config.phones.length !== 12 ||
    config.phones.some((phone) => typeof phone !== 'string' || !/^\+[1-9]\d{7,14}$/.test(phone))
  )
    fail(503, 'dispatch_configuration_unavailable');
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
