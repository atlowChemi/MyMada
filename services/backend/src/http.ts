import { ensureUser, activeUser } from '@mymada/db/users';
import type { DictionaryReview, Notification } from '@mymada/notification-types';
import { Hono } from 'hono';
import { bodyLimit } from 'hono/body-limit';
import { HTTPException } from 'hono/http-exception';
import { ActivationConfigurationError } from '@mymada/common/activation';
import { authenticate, type AuthConfig } from './auth.ts';

export interface ApiBindings extends AuthConfig {
  DB: D1Database;
  NOTIFICATIONS: Pick<Queue<Notification>, 'sendBatch'>;
  DICTIONARY_AI?: Pick<Queue<DictionaryReview>, 'sendBatch'>;
  DISPATCH_CONFIG?: R2Bucket;
  PUBLISHED_DICTIONARY?: KVNamespace;
  // 32 random bytes, base64 encoded. Required for approvals; never returned.
  ACTIVATION_KEY?: string;
  ACTIVATION_LINK_URL?: string;
  ADMIN_INVITATION_LINK_URL?: string;
  ADMIN_APP_SHA256_CERT_FINGERPRINTS?: string;
}
export type ApiEnv = {
  Bindings: ApiBindings;
  Variables: {
    uid: string;
    displayName: string | null;
    verifiedEmail: string | null;
    authTime: number;
    recoverable: boolean;
  };
};

export const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export function fail(status: 400 | 403 | 404 | 409 | 503, error: string): never {
  throw new HTTPException(status, { res: Response.json({ error }, { status }) });
}

export function object(value: unknown, keys: string[]): Record<string, unknown> {
  if (
    !value ||
    typeof value !== 'object' ||
    Array.isArray(value) ||
    Object.keys(value).some((key) => !keys.includes(key))
  )
    fail(400, 'invalid_payload');
  return value as Record<string, unknown>;
}

export function text(
  value: unknown,
  max: number,
  { multiline = false }: { multiline?: boolean } = {},
): string {
  if (
    typeof value !== 'string' ||
    !value.trim() ||
    value.trim().length > max ||
    value
      .split('')
      .some(
        (char) =>
          (char.charCodeAt(0) < 32 || char.charCodeAt(0) === 127) &&
          !(multiline && '\t\r\n'.includes(char)),
      )
  )
    fail(400, 'invalid_payload');
  return value.trim();
}

export function authenticatedRoutes({ provisionUser = true }: { provisionUser?: boolean } = {}) {
  const app = new Hono<ApiEnv>();
  app.use(
    '*',
    bodyLimit({ maxSize: 8192, onError: (c) => c.json({ error: 'payload_too_large' }, 413) }),
  );
  app.use('*', async (c, next) => {
    const identity = await authenticate(c.req.raw, c.env);
    if (!identity) return c.json({ error: 'auth_required' }, 401);
    c.set('uid', identity.actorId);
    c.set('displayName', identity.displayName);
    c.set('verifiedEmail', identity.verifiedEmail);
    c.set('authTime', identity.authTime);
    c.set('recoverable', identity.recoverable);
    if (provisionUser) {
      await ensureUser.run(c.env.DB, { uid: identity.actorId });
      const active = await activeUser.run(c.env.DB, { uid: identity.actorId });
      if (!active) return c.json({ error: 'active_user_required' }, 403);
    }
    await next();
  });
  app.onError((error, c) => {
    if (error instanceof ActivationConfigurationError)
      return c.json({ error: 'activation_not_configured' }, 503);
    if (error instanceof HTTPException) return error.getResponse();
    if (error instanceof SyntaxError) return c.json({ error: 'invalid_json' }, 400);
    // Never log request payloads, SQL parameters or activation material.
    return c.json({ error: 'internal_error' }, 500);
  });
  return app;
}
