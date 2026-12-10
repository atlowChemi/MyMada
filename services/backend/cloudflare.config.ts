import { bindings, defineConfig, exports } from 'cf/config';

export default defineConfig(({ mode }) => {
  if (mode !== 'development' && mode !== 'staging') {
    throw new Error('Select development or staging; production is not configured.');
  }
  const name = `mymada-backend-${mode}`;
  return {
    worker: {
      name,
      entrypoint: './src/index.ts',
      compatibilityDate: '2026-12-08',
      env: {
        DB: bindings.d1({ name: `${name}-sync` }),
        SEGMENTS: bindings.r2({ name: `${name}-segments` }),
        COORDINATOR: bindings.durableObject({ worker: name, exportName: 'Coordinator' }),
        FIREBASE_PROJECT_ID: bindings.text('project-3918384647339420127'),
      },
      exports: {
        Coordinator: exports.durableObject({ storage: 'sqlite' }),
      },
    },
  };
});
