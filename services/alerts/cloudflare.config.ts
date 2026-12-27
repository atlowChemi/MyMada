import { bindings, defineConfig, triggers } from 'cf/config';
import { loadEnv } from 'vite';

export default defineConfig(({ mode = 'development' }) => {
  if (!['development', 'staging', 'production'].includes(mode))
    throw new Error('Invalid Alerts environment');
  const env = loadEnv(mode, import.meta.dirname, '');
  const local = mode === 'development';
  if (!local && (!env.BACKEND_D1_ID || !env.CLOUDFLARE_ACCOUNT_ID))
    throw new Error(`Missing ${mode} account or D1 ID`);
  return {
    accountId: env.CLOUDFLARE_ACCOUNT_ID,
    worker: {
      name: `mymada-alerts-${mode}`,
      compatibilityDate: '2026-12-08',
      entrypoint: './src/index.ts',
      workersDev: false,
      previewUrls: false,
      env: {
        ENVIRONMENT: bindings.text(mode),
        DB: bindings.d1({
          name: `mymada-backend-${mode}-sync`,
          ...(!local ? { id: env.BACKEND_D1_ID } : {}),
        }),
      },
      triggers: [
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
