import { bindings, defineConfig, exports, triggers } from 'cf/config';
import { loadEnv } from 'vite';
import type { DictionaryReview, Notification } from '@mymada/notification-types';

export default defineConfig(({ mode }) => {
  const environment = mode ?? 'development';
  if (!['development', 'staging', 'production'].includes(environment)) {
    throw new Error(`Unknown backend environment: ${environment}`);
  }
  const env = loadEnv(environment, import.meta.dirname, '');
  const local = environment === 'development';
  const projectId = env.FIREBASE_PROJECT_ID ?? (local ? 'demo-mymada' : undefined);
  if (!projectId || (!local && (!env.BACKEND_D1_ID || !env.CLOUDFLARE_ACCOUNT_ID))) {
    throw new Error(
      `Set FIREBASE_PROJECT_ID, BACKEND_D1_ID and CLOUDFLARE_ACCOUNT_ID for ${environment}.`,
    );
  }
  const name = `mymada-backend-${environment}`;
  return {
    accountId: env.CLOUDFLARE_ACCOUNT_ID,
    worker: {
      name,
      entrypoint: './src/index.ts',
      compatibilityDate: '2026-12-08',
      observability: {
        redactQueryString: true,
        logs: { enabled: true, headSamplingRate: 1, invocationLogs: true, persist: true },
        traces: { enabled: true, headSamplingRate: 1, persist: true },
        issues: { enabled: true },
      },
      env: {
        ENVIRONMENT: bindings.text(environment),
        ...(environment !== 'production' && env.ENABLE_ALERT_DELIVERY === 'true'
          ? {
              ALERTS: bindings.worker({
                worker: `mymada-alerts-${environment}`,
                exportName: 'IncidentWake',
              }),
            }
          : {}),
        NOTIFICATIONS: bindings.queue<Notification>({
          name: `mymada-notifications-${environment}`,
        }),
        ...(env.ENABLE_DICTIONARY_AI === 'true'
          ? {
              DICTIONARY_AI: bindings.queue<DictionaryReview>({
                name: `mymada-dictionary-ai-${environment}`,
              }),
            }
          : {}),
        DB: bindings.d1({
          name: `${name}-sync`,
          ...(!local ? { id: env.BACKEND_D1_ID } : {}),
        }),
        SEGMENTS: bindings.r2({ name: `${name}-segments` }),
        DISPATCH_CONFIG: bindings.r2({ name: `${name}-dispatch-config` }),
        ...(local || env.DICTIONARY_KV_ID
          ? { PUBLISHED_DICTIONARY: bindings.kv(local ? {} : { id: env.DICTIONARY_KV_ID }) }
          : {}),
        COORDINATOR: bindings.durableObject({ worker: name, exportName: 'Coordinator' }),
        FIREBASE_PROJECT_ID: bindings.text(projectId),
        FIREBASE_SERVICE_ACCOUNT: bindings.secret(),
        ...(env.ACTIVATION_KEY ? { ACTIVATION_KEY: bindings.secret() } : {}),
        ACTIVATION_LINK_URL: bindings.text(
          env.ACTIVATION_LINK_URL || `${env.BACKEND_URL || 'https://activation.invalid'}/activate`,
        ),
        ...(env.ADMIN_INVITATION_LINK_URL
          ? { ADMIN_INVITATION_LINK_URL: bindings.text(env.ADMIN_INVITATION_LINK_URL) }
          : {}),
        ...(env.ADMIN_APP_SHA256_CERT_FINGERPRINTS
          ? {
              ADMIN_APP_SHA256_CERT_FINGERPRINTS: bindings.text(
                env.ADMIN_APP_SHA256_CERT_FINGERPRINTS,
              ),
            }
          : {}),
      },
      exports: {
        DictionaryReviewStore: exports.worker(),
        Coordinator: exports.durableObject({ storage: 'sqlite' }),
      },
      triggers: [triggers.scheduled({ schedule: '* * * * *' })],
    },
  };
});
