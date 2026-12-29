import { bindings, defineConfig, triggers } from 'cf/config';
import type { Notification } from '@mymada/notification-types';
import { loadEnv } from 'vite';
import { queueRetries } from './src/retry.ts';

export default defineConfig(({ mode = 'development' }) => {
  if (!['development', 'staging', 'production'].includes(mode))
    throw new Error(`Unknown notifications environment: ${mode}`);
  const name = `mymada-notifications-${mode}`;
  const env = loadEnv(mode, import.meta.dirname, '');
  const local = mode === 'development';
  const project = env.FIREBASE_PROJECT_ID || (local ? 'demo-mymada' : '');
  const backend = env.BACKEND_URL || (local ? 'https://backend.invalid' : '');
  if (!project || !backend || (!local && (!env.BACKEND_D1_ID || !env.CLOUDFLARE_ACCOUNT_ID)))
    throw new Error(
      `Missing Firebase project, backend URL, D1 ID or Cloudflare account for ${mode}`,
    );

  function link(value: string | undefined, path: string) {
    const url = new URL(value || `${backend}${path}`);
    if (
      url.protocol !== 'https:' ||
      url.username ||
      url.password ||
      url.search ||
      url.hash ||
      url.pathname !== path
    )
      throw new Error(`Expected an HTTPS ${path} link without credentials, query or fragment`);
    return bindings.text(url.href);
  }
  return {
    accountId: env.CLOUDFLARE_ACCOUNT_ID,
    worker: {
      name,
      compatibilityDate: '2026-12-08',
      entrypoint: './src/index.ts',
      workersDev: false,
      previewUrls: false,
      env: {
        ENVIRONMENT: bindings.text(mode),
        ...(mode !== 'production' && env.ENABLE_ALERT_DELIVERY === 'true'
          ? {
              ALERTS: bindings.worker({
                worker: `mymada-alerts-${mode}`,
                exportName: 'IncidentWake',
              }),
            }
          : {}),
        NOTIFICATIONS: bindings.queue<Notification>({ name }),
        DB: bindings.d1({
          name: `mymada-backend-${mode}-sync`,
          ...(!local ? { id: env.BACKEND_D1_ID } : {}),
        }),
        FIREBASE_PROJECT_ID: bindings.text(project),
        FIREBASE_SERVICE_ACCOUNT: bindings.secret(),
        ACTIVATION_KEY: bindings.secret(),
        RESEND_API_KEY: bindings.secret(),
        ACTIVATION_LINK_URL: link(env.ACTIVATION_LINK_URL, '/activate'),
        ADMIN_INVITATION_LINK_URL: link(env.ADMIN_INVITATION_LINK_URL, '/admin-invite'),
      },
      triggers: [
        triggers.queue({
          name,
          deadLetterQueue: `${name}-dlq`,
          maxBatchTimeout: 0,
          maxRetries: queueRetries,
          retryDelay: 60,
        }),
      ],
    },
  };
});
