import { defineConfig, triggers } from 'cf/config';

export default defineConfig(({ mode = 'development' }) => {
  if (!['development', 'staging', 'production'].includes(mode))
    throw new Error(`Unknown notifications environment: ${mode}`);
  const name = `mymada-notifications-${mode}`;
  return {
    worker: {
      name,
      compatibilityDate: '2026-12-08',
      entrypoint: './src/index.ts',
      workersDev: false,
      previewUrls: false,
      triggers: [
        triggers.queue({
          name,
          deadLetterQueue: `${name}-dlq`,
          maxBatchTimeout: 0,
          maxRetries: 3,
          retryDelay: 60,
        }),
      ],
    },
  };
});
