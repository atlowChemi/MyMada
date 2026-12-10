import { createWorkersFetchHandler, D1ServerStorage, R2SegmentStore, SyncularRealtimeHost } from '@syncular/server-workers';
import { authenticate } from './auth.ts';
import { resolveScopes, schema } from './schema.ts';

interface Env {
  DB: D1Database;
  SEGMENTS: R2Bucket;
  COORDINATOR: DurableObjectNamespace;
  FIREBASE_PROJECT_ID: string;
}

const config = (env: Env, storage: D1ServerStorage) => ({
  schema, storage, segments: new R2SegmentStore(env.SEGMENTS), resolveScopes,
});

export class Coordinator {
  private readonly host: SyncularRealtimeHost;
  constructor(state: DurableObjectState, env: Env) {
    this.host = new SyncularRealtimeHost(state, env.DB, {
      syncConfig: storage => config(env, storage),
    });
  }
  fetch(request: Request) { return this.host.fetch(request); }
  webSocketMessage(ws: WebSocket, message: ArrayBuffer | string) {
    return this.host.webSocketMessage(ws, message);
  }
  webSocketClose(ws: WebSocket) { return this.host.webSocketClose(ws); }
  webSocketError(ws: WebSocket) { return this.host.webSocketError(ws); }
  alarm() { return this.host.alarm(); }
}

export default {
  fetch: createWorkersFetchHandler<Env>({
    config: env => ({
      config: config(env, new D1ServerStorage(env.DB)),
      authenticate: request => authenticate(request, env.FIREBASE_PROJECT_ID),
    }),
    realtime: env => ({
      namespace: env.COORDINATOR,
      authenticate: async request => {
        const identity = await authenticate(request, env.FIREBASE_PROJECT_ID);
        const clientId = new URL(request.url).searchParams.get('clientId');
        return identity && clientId ? { ...identity, clientId } : undefined;
      },
    }),
  }),
};
