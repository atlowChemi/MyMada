import assert from 'node:assert/strict';
import { test } from 'node:test';
import { emptyD1 } from './database.ts';

await test('empty D1 fixtures do not share storage', async (t) => {
  const first = await emptyD1(t);
  await first.prepare('CREATE TABLE marker (id INTEGER)').run();
  const second = await emptyD1(t);
  assert.equal(
    await second.prepare("SELECT name FROM sqlite_master WHERE name='marker'").first(),
    null,
  );
});
