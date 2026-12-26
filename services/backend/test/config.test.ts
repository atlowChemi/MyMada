import assert from 'node:assert/strict';
import { test } from 'node:test';
import config from '../cloudflare.config.ts';

await test('deployment environments use supplied settings and separate resources', () => {
  const settings = {
    ENABLE_DICTIONARY_AI: '',
    FIREBASE_PROJECT_ID: 'deployment-test-project',
    CLOUDFLARE_ACCOUNT_ID: 'test-account',
    BACKEND_D1_ID: 'test-database',
    ACTIVATION_KEY: '',
    RESEND_API_KEY: '',
    BACKEND_URL: 'https://backend.example.test',
    ACTIVATION_LINK_URL: '',
  };
  const previous = Object.fromEntries(Object.keys(settings).map((key) => [key, process.env[key]]));
  Object.assign(process.env, settings);
  try {
    const local = config({ mode: undefined, isPreview: false });
    assert.equal(local.worker.name, 'mymada-backend-development');
    assert.equal('id' in local.worker.env.DB, false);
    assert.equal('ACTIVATION_KEY' in local.worker.env, false);
    assert.equal('DICTIONARY_AI' in local.worker.env, false);
    process.env.ENABLE_DICTIONARY_AI = 'true';
    process.env.ACTIVATION_KEY = 'test-secret-binding';
    process.env.RESEND_API_KEY = 'test-resend-binding';
    for (const mode of ['staging', 'production']) {
      const result = config({ mode, isPreview: false });
      assert.equal(result.accountId, settings.CLOUDFLARE_ACCOUNT_ID);
      assert.equal(result.worker.env.DB.id, settings.BACKEND_D1_ID);
      assert.equal(result.worker.env.FIREBASE_PROJECT_ID.value, settings.FIREBASE_PROJECT_ID);
      assert.deepEqual(result.worker.env.ACTIVATION_KEY, { type: 'secret' });
      assert.equal('RESEND_API_KEY' in result.worker.env, false);
      assert.equal(result.worker.env.NOTIFICATIONS.name, `mymada-notifications-${mode}`);
      assert.equal(result.worker.env.DICTIONARY_AI?.name, `mymada-dictionary-ai-${mode}`);
      assert.equal(result.worker.env.ACTIVATION_LINK_URL.value, `${settings.BACKEND_URL}/activate`);
      assert.deepEqual(result.worker.triggers, [{ type: 'scheduled', schedule: '* * * * *' }]);
      assert.equal(result.worker.env.SEGMENTS.name, `mymada-backend-${mode}-segments`);
      assert.equal(
        result.worker.env.DISPATCH_CONFIG.name,
        `mymada-backend-${mode}-dispatch-config`,
      );
      assert.equal(result.worker.env.COORDINATOR.worker, result.worker.name);
    }
    assert.throws(() => config({ mode: 'typo', isPreview: false }), /Unknown backend environment/);
    process.env.BACKEND_D1_ID = '';
    assert.throws(() => config({ mode: 'production', isPreview: false }), /BACKEND_D1_ID/);
  } finally {
    for (const [key, value] of Object.entries(previous)) {
      if (value === undefined) delete process.env[key];
      else process.env[key] = value;
    }
  }
});
