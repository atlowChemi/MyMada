import { bindings, defineConfig, exports, triggers } from 'cf/config';
import { loadEnv } from 'vite';

export default defineConfig(({ mode = 'development' }) => {
  if (!['development', 'staging', 'production'].includes(mode))
    throw new Error('Invalid Alerts environment');
  const env = loadEnv(mode, import.meta.dirname, '');
  const local = mode === 'development';
  const delivery = env.ENABLE_ALERT_DELIVERY === 'true';
  if (delivery && (mode === 'production' || !env.FIREBASE_PROJECT_ID))
    throw new Error('Alert delivery requires a nonproduction Firebase project');
  if (!local && (!env.BACKEND_D1_ID || !env.CLOUDFLARE_ACCOUNT_ID))
    throw new Error(`Missing ${mode} account or D1 ID`);
  return {
    accountId: env.CLOUDFLARE_ACCOUNT_ID,
    worker: {
      name: `mymada-alerts-${mode}`,
      compatibilityDate: '2026-12-08',
      entrypoint: delivery ? './src/worker.ts' : './src/index.ts',
      ...(delivery ? { exports: { IncidentWake: exports.worker() } } : {}),
      workersDev: false,
      previewUrls: false,
      env: {
        ENVIRONMENT: bindings.text(mode),
        ...(delivery
          ? {
              ENABLE_ALERT_DELIVERY: bindings.text('true'),
              FIREBASE_PROJECT_ID: bindings.text(env.FIREBASE_PROJECT_ID!),
              FIREBASE_SERVICE_ACCOUNT: bindings.secret(),
              RESEND_API_KEY: bindings.secret(),
            }
          : {}),
        DB: bindings.d1({
          name: `mymada-backend-${mode}-sync`,
          ...(!local ? { id: env.BACKEND_D1_ID } : {}),
        }),
      },
      triggers: [
        ...(delivery ? [triggers.scheduled({ schedule: '0 * * * *' })] : []),
        triggers.queue({
          name: `mymada-notifications-${mode}-dlq`,
          maxRetries: 100,
          retryDelay: 900,
          maxBatchSize: 10,
        }),
      ],
    },
  };
});
