import { authenticatedRoutes, fail, object, text, uuid } from './http.ts';

export const devices = authenticatedRoutes();

devices.put('/:id', async (c) => {
  const id = c.req.param('id').toLowerCase();
  if (!uuid.test(id)) fail(400, 'invalid_installation_id');
  const body = object(await c.req.json(), ['token']);
  const token = text(body.token, 4096);
  if (/\s/.test(token)) fail(400, 'invalid_token');
  try {
    const result =
      await c.env.DB.prepare(`INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at)
      VALUES (?,?,?,?) ON CONFLICT(installation_id) DO UPDATE SET
      fcm_token=excluded.fcm_token, updated_at=excluded.updated_at WHERE user_devices.user_uid=excluded.user_uid`)
        .bind(c.get('uid'), id, token, Date.now())
        .run();
    if (result.meta.changes !== 1) fail(409, 'device_registration_conflict');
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
  await c.env.DB.prepare('DELETE FROM user_devices WHERE user_uid=? AND installation_id=?')
    .bind(c.get('uid'), id)
    .run();
  return c.body(null, 204);
});
