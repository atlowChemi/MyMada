import { authenticatedRoutes, fail, object, text } from './http.ts';

export const profile = authenticatedRoutes();

profile.get('/', async (c) => {
  const row = await c.env.DB.prepare(
    'SELECT firebase_uid AS uid, name, email FROM users WHERE firebase_uid=?',
  )
    .bind(c.get('uid'))
    .first();
  return c.json(row);
});

profile.put('/', async (c) => {
  const body = object(await c.req.json(), ['name', 'email']);
  const name = text(body.name, 200);
  const email = text(body.email, 254);
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) fail(400, 'invalid_email');
  // Profile contact details are user-supplied, not evidence of mailbox verification.
  await c.env.DB.prepare('UPDATE users SET name=?, email=? WHERE firebase_uid=?')
    .bind(name, email, c.get('uid'))
    .run();
  return c.json({ uid: c.get('uid'), name, email });
});

// Caller-owned display text only: contact email and authority are never patched here.
profile.patch('/', async (c) => {
  const body = object(await c.req.json(), ['name']);
  const name = text(body.name, 200);
  await c.env.DB.prepare('UPDATE users SET name=? WHERE firebase_uid=?')
    .bind(name, c.get('uid'))
    .run();
  return c.json({ uid: c.get('uid'), name });
});
