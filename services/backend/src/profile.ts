import { authenticatedRoutes, fail, object, text } from './http.ts';
import getProfile from './queries/users/get-profile.sql';
import updateProfile from './queries/users/update-profile.sql';
import updateName from './queries/users/update-name.sql';

export const profile = authenticatedRoutes();

profile.get('/', async (c) => {
  const row = await getProfile.run(c.env.DB, { uid: c.get('uid') });
  return c.json(row);
});

profile.put('/', async (c) => {
  const body = object(await c.req.json(), ['name', 'email']);
  const name = text(body.name, 200);
  const email = text(body.email, 254);
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) fail(400, 'invalid_email');
  // Profile contact details are user-supplied, not evidence of mailbox verification.
  await updateProfile.run(c.env.DB, { uid: c.get('uid'), name, email });
  return c.json({ uid: c.get('uid'), name, email });
});

// Caller-owned display text only: contact email and authority are never patched here.
profile.patch('/', async (c) => {
  const body = object(await c.req.json(), ['name']);
  const name = text(body.name, 200);
  await updateName.run(c.env.DB, { uid: c.get('uid'), name });
  return c.json({ uid: c.get('uid'), name });
});
