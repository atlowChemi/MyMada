import type { TestContext } from 'node:test';
import { generateKeyPairSync } from 'node:crypto';
import { Miniflare } from 'miniflare';
import { migrationStatements } from '@mymada/db/migrations';
export async function fixture(t: TestContext) {
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'delivery',
          compatibilityDate: '2026-12-08',
          env: { DB: { type: 'd1', name: 'delivery' } },
          manifest: {
            mainModule: 'index.js',
            modules: { 'index.js': { type: 'esm', contents: 'export default {}' } },
          },
        },
      },
    ],
  });
  t.after(() => mf.dispose());
  const DB = await mf.getD1Database('DB');
  for (const sql of migrationStatements()) await DB.prepare(sql).run();
  return {
    DB,
    ACTIVATION_KEY: btoa('a'.repeat(32)),
    ACTIVATION_LINK_URL: 'https://example.invalid/activate',
    RESEND_API_KEY: 'test-resend',
    ADMIN_INVITATION_LINK_URL: 'https://example.invalid/admin-invite',
    FIREBASE_PROJECT_ID: 'test-project',
    FIREBASE_SERVICE_ACCOUNT: JSON.stringify({
      client_email: 'mock@example.invalid',
      private_key: generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey.export({
        format: 'pem',
        type: 'pkcs8',
      }),
    }),
  };
}
