import { WorkerEntrypoint } from 'cloudflare:workers';
import { pruneOccurrences, pruneIncidents, pruneDeliveries, pruneFanout } from '@mymada/db/alerts';
import { batch } from 'reylo';
import type {
  ReviewStore,
  ReviewTarget,
  Verdict,
  DuplicateCheck,
} from '@mymada/common/dictionary-ai';
import { reviewStore } from './dictionary-ai.ts';
import {
  createWorkersFetchHandler,
  D1ServerStorage,
  durableObjectRealtimeNotifier,
  R2SegmentStore,
  SyncularRealtimeHost,
} from '@syncular/server-workers';
import { authenticate, type AuthConfig } from './auth.ts';
import { resolveScopes, schema, supportedSchemas } from './schema.ts';
import { compileSchema } from '@syncular/server';
import { Hono } from 'hono';
import { getPath } from 'hono/utils/url';
import { admin } from './admin.ts';
import { requests } from './requests.ts';
import { profile } from './profile.ts';
import { devices, recovery } from './devices.ts';
import { dispatch } from './dispatch.ts';
import { activation } from './activation.ts';
import { publishPending, publishChat } from './notifications.ts';
import type { ApiBindings } from './http.ts';
import { chat } from './chat.ts';
import { dictionary } from './dictionary.ts';
import { vitals } from './vitals.ts';
import {
  dictionaryPartition,
  dictionaryValidators,
  dictionaryReactions,
  drainDictionarySync,
} from './dictionary-sync.ts';
import { scheduledSync } from './sync-schedule.ts';
import { chatPartition, chatValidators, chatReactions, drainChatSync } from './chat-sync.ts';
import { adminRequestPartition, publishAdminRequestRevision } from './admin/request-sync.ts';
import { adminChatPartition, publishAdminChatRevision } from './admin/chat-sync.ts';
import {
  accessValidators,
  accessReactions,
  accessPartition,
  drainAccessSync,
  wakesAccessSync,
} from './access-sync.ts';

interface Env extends AuthConfig, ApiBindings {
  DB: D1Database;
  SEGMENTS: R2Bucket;
  COORDINATOR: DurableObjectNamespace;
  ACTIVATION_KEY?: string;
}

// Named RPC entrypoint only. No HTTP route or credentials for the inference Worker.
export class DictionaryReviewStore extends WorkerEntrypoint<Env> implements ReviewStore {
  async claim(target: ReviewTarget) {
    if (!this.env.DICTIONARY_AI) return null;
    return reviewStore(this.env, (task) => this.ctx.waitUntil(task)).claim(target);
  }

  async finish(claim: string, verdict: Verdict, duplicates?: DuplicateCheck) {
    if (this.env.DICTIONARY_AI)
      await reviewStore(this.env, (task) => this.ctx.waitUntil(task)).finish(
        claim,
        verdict,
        duplicates,
      );
  }
}

const schemaWindow = supportedSchemas.map(compileSchema);
const config = (env: Env, storage: D1ServerStorage) => ({
  schema,
  schemaWindow,
  storage,
  segments: new R2SegmentStore(env.SEGMENTS),
  resolveScopes: resolveScopes(env),
  validators: { ...accessValidators, ...chatValidators, ...dictionaryValidators },
  reactionPlanner: async (input: Parameters<typeof accessReactions>[0]) => [
    ...(await accessReactions(input)),
    ...(await chatReactions(input)),
    ...(await dictionaryReactions(input)),
  ],
});

export class Coordinator {
  private readonly host: SyncularRealtimeHost;
  private readonly refresh: () => Promise<void>;
  private readonly pendingDrains = new Set<string>();
  constructor(
    private readonly state: DurableObjectState,
    private readonly env: Env,
  ) {
    this.host = new SyncularRealtimeHost(state, env.DB, {
      syncConfig: (storage) => ({
        ...config(env, storage),
        events: {
          emit: (event) => {
            if (event.type === 'reaction.queued') this.pendingDrains.add(event.partition);
          },
        },
      }),
    });
    // Use Syncular's public refresh protocol in-process, including after hibernation.
    const notifier = durableObjectRealtimeNotifier(
      {
        idFromName: (name) => name,
        get: () => ({ fetch: (request) => this.host.fetch(request) }),
      },
      { waitUntil: (promise) => state.waitUntil(promise) },
    );
    this.refresh = async () => {
      await notifier.refreshScopes('synthetic-v1');
      await notifier.refreshScopes(accessPartition);
      await notifier.refreshScopes(chatPartition);
      await notifier.refreshScopes(adminRequestPartition);
      await notifier.refreshScopes(adminChatPartition);
      await notifier.refreshScopes(dictionaryPartition);
    };
  }
  async fetch(request: Request) {
    await this.refresh();
    if (new URL(request.url).pathname === '/_internal/dictionary-drain') {
      await this.host.serialized((contextFor) =>
        drainDictionarySync(
          this.env,
          contextFor({ partition: dictionaryPartition, actorId: 'dictionary-publisher' }),
        ),
      );
      return new Response(null, { status: 204 });
    }
    if (new URL(request.url).pathname === '/_internal/chat-drain') {
      await this.host.serialized((contextFor) =>
        drainChatSync(
          this.env,
          contextFor({ partition: chatPartition, actorId: 'chat-publisher' }),
        ),
      );
      return new Response(null, { status: 204 });
    }
    if (new URL(request.url).pathname === '/_internal/admin-request-drain') {
      await this.host.serialized((contextFor) =>
        publishAdminRequestRevision(
          this.env.DB,
          contextFor({ partition: adminRequestPartition, actorId: 'access-publisher' }),
        ),
      );
      return new Response(null, { status: 204 });
    }
    if (new URL(request.url).pathname === '/_internal/admin-chat-drain') {
      await this.host.serialized((contextFor) =>
        publishAdminChatRevision(
          this.env.DB,
          contextFor({ partition: adminChatPartition, actorId: 'chat-publisher' }),
        ),
      );
      return new Response(null, { status: 204 });
    }
    if (new URL(request.url).pathname === '/_internal/access-drain') {
      await this.host.serialized((contextFor) =>
        drainAccessSync(
          this.env,
          contextFor({ partition: accessPartition, actorId: 'access-publisher' }),
        ),
      );
      return new Response(null, { status: 204 });
    }
    try {
      return await this.host.fetch(request);
    } finally {
      this.wakeReactions();
    }
  }
  async webSocketMessage(ws: WebSocket, message: ArrayBuffer | string) {
    // Syncular authorizes each round. A host-wide refresh here rechecks every
    // session (even for acknowledgements) and broadcasts spurious scopes events.
    // Keep explicit refreshes before fanout in fetch() and for idle revocation in alarm().
    try {
      await this.host.webSocketMessage(ws, message);
    } finally {
      this.wakeReactions();
    }
  }
  private wakeReactions() {
    // Both HTTP and socket rounds emit reaction.queued only for committed work.
    for (const partition of this.pendingDrains) {
      if (partition === chatPartition) this.state.waitUntil(wakeChatSync(this.env));
      else if (partition === accessPartition) this.state.waitUntil(wakeAccessSync(this.env));
      else if (partition === dictionaryPartition)
        this.state.waitUntil(wakeDictionarySync(this.env));
    }
    this.pendingDrains.clear();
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

const syncHandler = (partition: string) =>
  createWorkersFetchHandler<Env>({
    config: (env) => ({
      config: config(env, new D1ServerStorage(env.DB)),
      authenticate: async (request) => {
        const identity = await authenticate(request, env);
        return identity ? { ...identity, partition } : null;
      },
    }),
    realtime: (env) => ({
      namespace: env.COORDINATOR,
      authenticate: async (request) => {
        const identity = await authenticate(request, env);
        const clientId = new URL(request.url).searchParams.get('clientId');
        return identity && clientId ? { ...identity, partition, clientId } : undefined;
      },
    }),
  });
const sync = syncHandler('synthetic-v1');
const accessSync = syncHandler(accessPartition);
const chatSync = syncHandler(chatPartition);
const dictionarySync = syncHandler(dictionaryPartition);
const wakeDictionarySync = async (env: Env) => {
  const result = await env.COORDINATOR.get(env.COORDINATOR.idFromName(dictionaryPartition)).fetch(
    'https://coordinator/_internal/dictionary-drain',
  );
  if (!result.ok) throw new Error('Dictionary sync maintenance failed');
};
const wakeChatSync = async (env: Env) => {
  const result = await env.COORDINATOR.get(env.COORDINATOR.idFromName(chatPartition)).fetch(
    'https://coordinator/_internal/chat-drain',
  );
  if (!result.ok) throw new Error('Chat sync maintenance failed');
  const adminResult = await env.COORDINATOR.get(
    env.COORDINATOR.idFromName(adminChatPartition),
  ).fetch('https://coordinator/_internal/admin-chat-drain');
  if (!adminResult.ok) throw new Error('Admin chat sync maintenance failed');
};
const adminRequestSync = syncHandler(adminRequestPartition);
const adminChatSync = syncHandler(adminChatPartition);
const wakeAccessSync = async (env: Env) => {
  const result = await env.COORDINATOR.get(env.COORDINATOR.idFromName(accessPartition)).fetch(
    'https://coordinator/_internal/access-drain',
  );
  if (!result.ok) throw new Error('Access sync maintenance failed');
  const adminResult = await env.COORDINATOR.get(
    env.COORDINATOR.idFromName(adminRequestPartition),
  ).fetch('https://coordinator/_internal/admin-request-drain');
  if (!adminResult.ok) throw new Error('Admin request sync maintenance failed');
};

const app = new Hono<{ Bindings: Env }>();
app.all('/dictionary/*', (c) => {
  const url = new URL(c.req.url);
  url.pathname = url.pathname.slice('/dictionary'.length);
  return dictionarySync(new Request(url, c.req.raw), c.env, c.executionCtx);
});
app.all('/chat/*', (c) => {
  const url = new URL(c.req.url);
  url.pathname = url.pathname.slice('/chat'.length);
  return chatSync(new Request(url, c.req.raw), c.env, c.executionCtx);
});
app.all('/admin-requests/*', (c) => {
  const url = new URL(c.req.url);
  url.pathname = url.pathname.slice('/admin-requests'.length);
  return adminRequestSync(new Request(url, c.req.raw), c.env, c.executionCtx);
});
app.all('/admin-chats/*', (c) => {
  const url = new URL(c.req.url);
  url.pathname = url.pathname.slice('/admin-chats'.length);
  return adminChatSync(new Request(url, c.req.raw), c.env, c.executionCtx);
});
app.all('/access/*', (c) => {
  const url = new URL(c.req.url);
  url.pathname = url.pathname.slice('/access'.length);
  return accessSync(new Request(url, c.req.raw), c.env, c.executionCtx);
});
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
    ...(context.env.ADMIN_APP_SHA256_CERT_FINGERPRINTS?.split(',').filter((value) =>
      /^(?:[0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2}$/.test(value.trim()),
    ).length
      ? [
          {
            relation: ['delegate_permission/common.handle_all_urls'],
            target: {
              namespace: 'android_app',
              package_name: 'atlow.mymadaadmin',
              sha256_cert_fingerprints: context.env.ADMIN_APP_SHA256_CERT_FINGERPRINTS.split(',')
                .map((value) => value.trim())
                .filter((value) => /^(?:[0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2}$/.test(value)),
            },
          },
        ]
      : []),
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
app.route('/api/recovery', recovery);
app.route('/api/dispatch', dispatch);
app.route('/api/chat', chat);
app.route('/api/dictionary', dictionary);
app.route('/api/vitals', vitals);
app.all('/api/*', (context) => context.json({ error: 'not_found' }, 404));
app.get('/activate', (c) => {
  c.header('Cache-Control', 'no-store');
  c.header('Referrer-Policy', 'no-referrer');
  c.header('Content-Security-Policy', "default-src 'none'; frame-ancestors 'none'");
  return c.text(
    'Open this link in MyMada on the installation that requested access, or enter the code from your email. Opening this page does not activate access.',
  );
});
app.get('/admin-invite', (c) => {
  c.header('Cache-Control', 'no-store');
  c.header('Referrer-Policy', 'no-referrer');
  c.header('Content-Security-Policy', "default-src 'none'; frame-ancestors 'none'");
  return c.text(
    'MyMada Admin invitation / הזמנה לניהול MyMada\nOpen the original email link in the admin app and sign in with the invited Google email. If the app is not installed, ask the inviting administrator for the approved installation, then reopen the original link. This page does not accept invitations or grant access.',
  );
});
app.all('*', (context) => sync(context.req.raw, context.env, context.executionCtx));

export default {
  fetch: async (request: Request, env: Env, ctx: ExecutionContext) => {
    const response = await app.fetch(request, env, ctx);
    if (request.method === 'POST' && response.ok && getPath(request) === '/api/dictionary/commands')
      ctx.waitUntil(wakeDictionarySync(env));
    if (request.method === 'POST' && response.ok && wakesAccessSync(getPath(request)))
      ctx.waitUntil(wakeAccessSync(env));
    if (
      request.method === 'POST' &&
      response.ok &&
      (new URL(request.url).pathname.startsWith('/api/chat/') ||
        new URL(request.url).pathname === '/api/admin/chats/seen')
    )
      ctx.waitUntil(wakeChatSync(env));
    return response;
  },
  scheduled: async (event: ScheduledController, env: Env, ctx: ExecutionContext) => {
    // Recovery only. Producers publish committed work; the consumer schedules retries.
    if (Math.floor(event.scheduledTime / 60_000) % 60 === 0) {
      ctx.waitUntil(publishPending(env));
      ctx.waitUntil(publishChat(env));
      const expiry = { cutoff: event.scheduledTime - 30 * 86_400_000 };
      ctx.waitUntil(
        batch(env.DB, [
          pruneOccurrences.bindParams(expiry),
          pruneIncidents.bindParams(expiry),
          pruneDeliveries.bindParams(expiry),
          pruneFanout.bindParams(expiry),
        ]),
      );
    }
    const work = await scheduledSync(env.DB, event.scheduledTime);
    if (work.access) ctx.waitUntil(wakeAccessSync(env));
    if (work.chat) ctx.waitUntil(wakeChatSync(env));
    if (work.dictionary) ctx.waitUntil(wakeDictionarySync(env));
  },
};
