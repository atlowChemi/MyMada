import { authenticatedRoutes, fail, object, text, uuid } from './http.ts';
import register from './queries/devices/register.sql';
import unregister from './queries/devices/unregister.sql';

export const devices = authenticatedRoutes();

devices.put('/:id', async (c) => {
  const id = c.req.param('id').toLowerCase();
  if (!uuid.test(id)) fail(400, 'invalid_installation_id');
  const { token: rawToken, app = 'mymada' } = object(await c.req.json(), ['token', 'app']);
  if (app !== 'mymada' && app !== 'admin') fail(400, 'invalid_app');
  const token = text(rawToken, 4096);
  if (/\s/.test(token)) fail(400, 'invalid_token');
  try {
    const result = await register.run(c.env.DB, {
      uid: c.get('uid'),
      id,
      token,
      app,
      now: Date.now(),
    });
    if (!result) fail(409, 'device_registration_conflict');
  } catch (error) {
    if (String(error).includes('UNIQUE constraint failed'))
      fail(409, 'device_registration_conflict');
    throw error;
  }
  return c.json({ installation_id: id });
});

devices.delete('/:id', async (c) => {
  const id = c.req.param('id').toLowerCase();
  if (!uuid.test(id)) fail(400, 'invalid_installation_id');
  await unregister.run(c.env.DB, { uid: c.get('uid'), id });
  return c.body(null, 204);
});
