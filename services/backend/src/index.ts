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

interface Env extends AuthConfig {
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
app.get('/api/me', async (context) => {
  const identity = await authenticate(context.req.raw, context.env);
  if (!identity) return context.json({ error: 'auth_required' }, 401);
  return context.json({ uid: identity.actorId });
});
// Reserve custom API routes; pass the sync protocol and WebSocket upgrade through unchanged.
app.route('/api/admin', admin);
app.route('/api/requests', requests);
app.route('/api/profile', profile);
app.route('/api/devices', devices);
app.all('/api/*', (context) => context.json({ error: 'not_found' }, 404));
app.all('*', (context) => sync(context.req.raw, context.env, context.executionCtx));

export default app;
