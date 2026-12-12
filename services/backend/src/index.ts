import {
  createWorkersFetchHandler,
  D1ServerStorage,
  durableObjectRealtimeNotifier,
  R2SegmentStore,
  SyncularRealtimeHost,
} from '@syncular/server-workers';
import { authenticate, type AuthConfig } from './auth.ts';
import { resolveScopes, schema } from './schema.ts';
import { Hono } from 'hono';
import { admin } from './admin.ts';
import { requests } from './requests.ts';
import { profile } from './profile.ts';
import { devices } from './devices.ts';
import { activation } from './activation.ts';
import { deliverPending } from './delivery.ts';
import type { ApiBindings } from './http.ts';

interface Env extends AuthConfig, ApiBindings {
  DB: D1Database;
  SEGMENTS: R2Bucket;
  COORDINATOR: DurableObjectNamespace;
  ACTIVATION_KEY?: string;
}

const config = (env: Env, storage: D1ServerStorage) => ({
  schema,
  storage,
  segments: new R2SegmentStore(env.SEGMENTS),
  resolveScopes: resolveScopes(env),
});

export class Coordinator {
  private readonly host: SyncularRealtimeHost;
  private readonly refresh: () => Promise<void>;
  constructor(state: DurableObjectState, env: Env) {
    this.host = new SyncularRealtimeHost(state, env.DB, {
      syncConfig: (storage) => config(env, storage),
    });
    // Use Syncular's public refresh protocol in-process, including after hibernation.
    const notifier = durableObjectRealtimeNotifier(
      {
        idFromName: (name) => name,
        get: () => ({ fetch: (request) => this.host.fetch(request) }),
      },
      { waitUntil: (promise) => state.waitUntil(promise) },
    );
    this.refresh = () => notifier.refreshScopes('synthetic-v1');
  }
  async fetch(request: Request) {
    await this.refresh();
    return this.host.fetch(request);
  }
  async webSocketMessage(ws: WebSocket, message: ArrayBuffer | string) {
    await this.refresh();
    return this.host.webSocketMessage(ws, message);
  }
  webSocketClose(ws: WebSocket) {
    return this.host.webSocketClose(ws);
  }
  webSocketError(ws: WebSocket) {
    return this.host.webSocketError(ws);
  }
  async alarm() {
    // ponytail: O(open sockets) lookups; batch account checks if this becomes costly.
    try {
      await this.refresh();
    } finally {
      await this.host.alarm();
    }
  }
}

const sync = createWorkersFetchHandler<Env>({
  config: (env) => ({
    config: config(env, new D1ServerStorage(env.DB)),
    authenticate: (request) => authenticate(request, env),
  }),
  realtime: (env) => ({
    namespace: env.COORDINATOR,
    authenticate: async (request) => {
      const identity = await authenticate(request, env);
      const clientId = new URL(request.url).searchParams.get('clientId');
      return identity && clientId ? { ...identity, clientId } : undefined;
    },
  }),
});

const app = new Hono<{ Bindings: Env }>();
app.get('/.well-known/assetlinks.json', (context) =>
  context.json([
    {
      relation: ['delegate_permission/common.handle_all_urls'],
      target: {
        namespace: 'android_app',
        package_name: 'atlow.chemi.mymada',
        sha256_cert_fingerprints: [
          '59:41:A1:B4:66:6C:2E:94:83:B2:2E:16:E7:25:3A:56:AA:61:55:0E:E8:DC:83:BF:0C:92:14:DE:5F:A8:06:02',
        ],
      },
    },
  ]),
);
app.get('/api/me', async (context) => {
  const identity = await authenticate(context.req.raw, context.env);
  if (!identity) return context.json({ error: 'auth_required' }, 401);
  return context.json({ uid: identity.actorId });
});
// Reserve custom API routes; pass the sync protocol and WebSocket upgrade through unchanged.
app.route('/api/admin', admin);
app.route('/api/requests', requests);
app.route('/api/requests', activation);
app.route('/api/profile', profile);
app.route('/api/devices', devices);
app.all('/api/*', (context) => context.json({ error: 'not_found' }, 404));
app.get('/activate', (c) => {
  c.header('Cache-Control', 'no-store');
  c.header('Referrer-Policy', 'no-referrer');
  c.header('Content-Security-Policy', "default-src 'none'; frame-ancestors 'none'");
  return c.text(
    'Open this link in MyMada on the installation that requested access, or enter the code from your email. Opening this page does not activate access.',
  );
});
app.all('*', (context) => sync(context.req.raw, context.env, context.executionCtx));

export default {
  fetch: app.fetch,
  scheduled: (_event: ScheduledController, env: Env, ctx: ExecutionContext) => {
    ctx.waitUntil(deliverPending(env));
  },
};
