import { bindings, defineConfig, triggers } from 'cf/config';

export default defineConfig(({ mode = 'development' }) => {
  if (!['development', 'staging', 'production'].includes(mode))
    throw new Error('Unknown dictionary AI environment');
  const name = `mymada-dictionary-ai-${mode}`;
  return {
    worker: {
      name,
      entrypoint: './src/index.ts',
      compatibilityDate: '2026-12-08',
      workersDev: false,
      previewUrls: false,
      env: {
        AI: bindings.ai(),
        REVIEWS: bindings.worker({
          worker: `mymada-backend-${mode}`,
          exportName: 'DictionaryReviewStore',
        }),
      },
      triggers: [triggers.queue({ name, maxBatchSize: 1, maxRetries: 1, retryDelay: 180 })],
    },
  };
});
